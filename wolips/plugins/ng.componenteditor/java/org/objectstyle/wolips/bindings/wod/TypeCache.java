package org.objectstyle.wolips.bindings.wod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.jdt.core.IImportDeclaration;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.internal.corext.util.JavaModelUtil;
import org.objectstyle.wolips.bindings.api.ApiCache;
import org.objectstyle.wolips.bindings.utils.BindingReflectionUtils;
import org.objectstyle.wolips.bindings.utils.KeyValueCodingNames;
import org.objectstyle.wolips.core.resources.types.LimitedLRUCache;
import org.objectstyle.wolips.core.resources.types.SubTypeHierarchyCache;
import org.objectstyle.wolips.core.resources.types.SuperTypeHierarchyCache;

public class TypeCache {
  private Map<IJavaProject, ApiCache> _apiCache;

  private LimitedLRUCache<IType, TypeCacheEntry> _typeCacheEntries;

  /**
   * Caches whether a type has any visible binding keys (after filtering).
   * Used by the Bindings Inspector's key browser to decide whether to show
   * a navigation arrow on a key — only types that would actually produce
   * a non-empty column get the arrow. Keyed by fully qualified type name
   * to avoid holding IType references that prevent GC.
   *
   * <p>Populated lazily by {@link #hasVisibleBindingKeys}. Cleared when
   * the type cache is cleared for a resource or type.
   */
  private Map<String, Boolean> _visibleKeysCache;

  public TypeCache() {
    _typeCacheEntries = new LimitedLRUCache<IType, TypeCacheEntry>(1000);
    _apiCache = new HashMap<IJavaProject, ApiCache>();
    _visibleKeysCache = new HashMap<String, Boolean>();
  }

  private TypeCacheEntry getTypeCacheEntry(IType type) throws JavaModelException {
    synchronized (_typeCacheEntries) {
      TypeCacheEntry entry = _typeCacheEntries.get(type);
      if (entry == null) {
        entry = new TypeCacheEntry(type);
        _typeCacheEntries.put(type, entry);
      }
      return entry;
    }
  }

  public ApiCache getApiCache(IJavaProject javaProject) {
    ApiCache apiCache;
    if (javaProject == null) {
      apiCache = new ApiCache();
    }
    else {
      synchronized (_apiCache) {
        apiCache = _apiCache.get(javaProject);
        if (apiCache == null) {
          apiCache = new ApiCache();
          _apiCache.put(javaProject, apiCache);
        }
      }
    }
    return apiCache;

  }

  public List<BindingValueKey> getBindingValueAccessorKeys(IJavaProject javaProject, IType type, String name) throws JavaModelException {
    return getTypeCacheEntry(type).getBindingValueAccessorKeys(javaProject, name);
  }

  public List<BindingValueKey> getBindingValueMutatorKeys(IJavaProject javaProject, IType type, String name) throws JavaModelException {
    return getTypeCacheEntry(type).getBindingValueMutatorKeys(javaProject, name);
  }

  /** Currently unused — retained for broader project-level cache invalidation. */
  private void clearCacheForProject(IProject project) {
    if (project != null) {
      List<IType> typesToClear = new LinkedList<IType>();
      synchronized (_typeCacheEntries) {
        for (Map.Entry<IType, TypeCacheEntry> entry : _typeCacheEntries.entrySet()) {
          IResource resource = entry.getValue().getResource();
          if (resource != null && project.equals(resource.getProject())) {
            typesToClear.add(entry.getKey());
          }
        }
        for (IType typeToClear : typesToClear) {
          clearCacheForType(typeToClear);
        }
      }
    }
  }

  public void clearCacheForResource(IResource resource) {
    if (resource != null) {
      List<IType> typesToClear = new LinkedList<IType>();
      synchronized (_typeCacheEntries) {
        for (Map.Entry<IType, TypeCacheEntry> entry : _typeCacheEntries.entrySet()) {
          if (resource.equals(entry.getValue().getResource())) {
            typesToClear.add(entry.getKey());
          }
        }
        for (IType typeToClear : typesToClear) {
          clearCacheForType(typeToClear);
        }
      }
    }
  }

  public void clearCacheForType(IType declaringType) {
    synchronized (_typeCacheEntries) {
      _typeCacheEntries.remove(declaringType);
    }
    if (declaringType != null) {
      synchronized (_visibleKeysCache) {
        _visibleKeysCache.remove(declaringType.getFullyQualifiedName());
      }
    }
  }

  public IType getTypeForNameInType(String typeName, IType declaringType) throws JavaModelException {
    return getTypeCacheEntry(declaringType).getTypeForName(typeName);
  }

  /** Currently unused — retained for a potential "clear all caches" action. */
  private void clearCache() {
    synchronized (_typeCacheEntries) {
      _typeCacheEntries.clear();
    }
    synchronized (_visibleKeysCache) {
      _visibleKeysCache.clear();
    }
  }

  public List<IType> getSupertypesOf(IType type) throws JavaModelException {
    try {
      return getTypeCacheEntry(type).getSupertypes();
    }
    catch (JavaModelException e) {
      clearCacheForType(type);
      throw e;
    }
  }

  public List<IType> getSubtypesOfInProject(IType type, IJavaProject project) throws JavaModelException {
    try {
      return getTypeCacheEntry(type).getSubtypesInProject(project);
    }
    catch (JavaModelException e) {
      clearCacheForType(type);
      throw e;
    }
  }

  /**
   * Returns whether the given type has any visible binding keys after
   * system binding filtering. Used by the Bindings Inspector to decide
   * whether a navigation arrow should be shown — only types that would
   * produce a non-empty key column are navigable.
   *
   * <p>The result is cached per fully qualified type name. The first call
   * for a given type performs a full {@link BindingReflectionUtils#getGroupedBindingValueKeys}
   * introspection; subsequent calls return the cached result.
   *
   * @param type the type to check
   * @return true if the type has at least one visible binding key
   */
  public boolean hasVisibleBindingKeys(IType type) throws JavaModelException {
    String fqn = type.getFullyQualifiedName();
    synchronized (_visibleKeysCache) {
      Boolean cached = _visibleKeysCache.get(fqn);
      if (cached != null) {
        return cached;
      }
    }

    // Compute outside the lock to avoid holding it during introspection
    boolean hasKeys = !BindingReflectionUtils.getGroupedBindingValueKeys("", type, this).isEmpty();

    synchronized (_visibleKeysCache) {
      _visibleKeysCache.put(fqn, hasKeys);
    }
    return hasKeys;
  }

  public class TypeCacheEntry {
    private IType _type;

    private IResource _resource;

    private Map<String, IType> _nextTypeCache;

    private Map<String, List<BindingValueKey>> _bindingValueAccessorKeys;

    private Map<String, List<BindingValueKey>> _bindingValueMutatorKeys;

    public TypeCacheEntry(IType type) throws JavaModelException {
      _type = type;
      _resource = _type.getUnderlyingResource();
      _nextTypeCache = new HashMap<String, IType>();
      _bindingValueAccessorKeys = new HashMap<String, List<BindingValueKey>>();
      _bindingValueMutatorKeys = new HashMap<String, List<BindingValueKey>>();
    }

    public IResource getResource() {
      return _resource;
    }

    public List<BindingValueKey> getBindingValueAccessorKeys(IJavaProject javaProject, String name) throws JavaModelException {
      synchronized (_bindingValueAccessorKeys) {
        List<BindingValueKey> bindingValueAccessorKeys = _bindingValueAccessorKeys.get(name);
        if (bindingValueAccessorKeys == null) {
          bindingValueAccessorKeys = getBindingKeys(javaProject, name, BindingReflectionUtils.ACCESSORS_OR_VOID);
          // Don't cache results from types with generic type parameters —
          // their resolved types vary by usage site.
          if (_type.getTypeParameters().length == 0 || bindingValueAccessorKeys.size() == 0) {
            _bindingValueAccessorKeys.put(name, bindingValueAccessorKeys);
          }
        }
        return bindingValueAccessorKeys;
      }
    }

    public List<BindingValueKey> getBindingValueMutatorKeys(IJavaProject javaProject, String name) throws JavaModelException {
      synchronized (_bindingValueMutatorKeys) {
        List<BindingValueKey> bindingValueMutatorKeys = _bindingValueMutatorKeys.get(name);
        if (bindingValueMutatorKeys == null) {
          bindingValueMutatorKeys = getBindingKeys(javaProject, name, BindingReflectionUtils.MUTATORS_ONLY);
          // Don't cache results from types with generic type parameters —
          // their resolved types vary by usage site.
          if (_type.getTypeParameters().length == 0 && bindingValueMutatorKeys.size() > 0) {
            _bindingValueMutatorKeys.put(name, bindingValueMutatorKeys);
          }
        }
        return bindingValueMutatorKeys;
      }
    }

    /**
     * The members key-value coding finds for the key {@code name}, best first, each as a key
     * named {@code name}.
     *
     * <p>Goes from the key to the member names KVC tries for it ({@link KeyValueCodingNames}),
     * not from members to derived key names: {@code URL} and {@code uRL} both reach
     * {@code getURL()}, and a field {@code aFooBar} mustn't stand in for {@code getAFOOBar()}
     * when the key is {@code aFOOBar}. So every member whose name starts like a candidate
     * (ignoring case) is collected from the whole hierarchy, without stopping at the first, and
     * only those KVC actually tries are kept, case-sensitively, in the order it tries them.
     * Within one rank the hierarchy order stands, so a subclass's member wins over its
     * superclass's.
     */
    private List<BindingValueKey> getBindingKeys(IJavaProject javaProject, String name, int accessorsOrMutators) throws JavaModelException {
      if (name.isEmpty()) {
        return List.of();
      }
      final boolean forWriting = accessorsOrMutators == BindingReflectionUtils.MUTATORS_ONLY;
      // Duplicates allowed: name() and getName() both derive the key "name", and dropping the
      // later one would lose the member KVC prefers. The ranking below orders them instead.
      final List<BindingValueKey> candidates = BindingReflectionUtils.getBindingKeys(javaProject, _type, name, false, accessorsOrMutators, true, TypeCache.this);

      record Ranked(int rank, BindingValueKey key) {
      }
      final List<Ranked> found = new ArrayList<>();
      for (BindingValueKey candidate : candidates) {
        final IMember member = candidate.getBindingMember();
        if (member == null) {
          // A collection operator (@count): no member, matched by name.
          if (name.equals(candidate.getBindingName())) {
            found.add(new Ranked(-1, candidate));
          }
          continue;
        }
        final int rank = KeyValueCodingNames.rank(name, member.getElementName(), member instanceof IMethod, forWriting);
        if (rank >= 0) {
          found.add(new Ranked(rank, candidate.getBindingName().equals(name) ? candidate : new BindingValueKey(name, _type, member, javaProject, TypeCache.this)));
        }
      }
      // List.sort is stable: equal ranks keep the hierarchy order.
      found.sort(Comparator.comparingInt(Ranked::rank));
      return found.stream().map(Ranked::key).toList();
    }

  	/**
  	 * Resolves a type name in the context of the declaring type.
  	 *
  	 * @param refTypeSig the type name in signature notation (for example 'QVector') this can also be an array type, but dimensions will be ignored.
  	 * @param declaringType the context for resolving (type where the reference was made in)
  	 * @return returns the fully qualified type name or build-in-type name. if a unresolved type couldn't be resolved null is returned
  	 * @throws JavaModelException thrown when the type can not be accessed
  	 */
  	private IType resolveType(String refTypeSig, IType declaringType) throws JavaModelException {
			IJavaProject javaProject = declaringType.getJavaProject();

			int arrayCount= Signature.getArrayCount(refTypeSig);
  		char type= refTypeSig.charAt(arrayCount);
  		if (type == Signature.C_UNRESOLVED) {
  			String name= ""; //$NON-NLS-1$
  			int bracket= refTypeSig.indexOf(Signature.C_GENERIC_START, arrayCount + 1);
  			if (bracket > 0)
  				name= refTypeSig.substring(arrayCount + 1, bracket);
  			else {
  				int semi= refTypeSig.indexOf(Signature.C_SEMICOLON, arrayCount + 1);
  				if (semi == -1) {
  					throw new IllegalArgumentException();
  				}
  				name= refTypeSig.substring(arrayCount + 1, semi);
  			}
  			
    		String dotTypeName = "." + name;
    		String dotBaseTypeName = null;
    		String dotExtensionTypeName = null;
    		int dotIndex = name.indexOf('.');
  			if (dotIndex != -1) {
    			// We might get a fully qualified type name -- Qcom.apple.jingle.eo.MZProgramNodeType;
  				IType resolvedType = javaProject.findType(name);
  				if (resolvedType != null) {
  					return resolvedType;
  				}
  				// If not, then this might be a nested type reference on another type, so let's split it to look for that in our imports later
  				dotBaseTypeName = "." + name.substring(0, dotIndex);
  				dotExtensionTypeName = name.substring(dotIndex);
  			}
  			
    		// Scan import declarations for the unresolved type name.
    		// getCompilationUnit() is null for binary types (e.g. java.util.List
    		// from the JDK) — skip the import scan and fall through to the
    		// other resolution strategies below.
    		if (declaringType.getCompilationUnit() != null) {
    			IImportDeclaration[] importDeclarations = declaringType.getCompilationUnit().getImports();
    			for (IImportDeclaration declaration : importDeclarations) {
    				String importName = declaration.getElementName();
    				// If it's a .* import, then pop off the package name and lookup the type
    				if (declaration.isOnDemand()) {
    					String packageName = importName.substring(0, importName.lastIndexOf('.'));
    					String possibleTypeName = packageName + dotTypeName;
    					IType onDemandPackageType = javaProject.findType(possibleTypeName);
    					if (onDemandPackageType != null) {
    						return onDemandPackageType;
    					}
    				}
    				// If it's not a .* import, then does the import end with our type name?
    				else if (importName.endsWith(dotTypeName)) {
    					IType importType = javaProject.findType(importName);
    					if (importType != null) {
    						return importType;
    					}
    				}
    				// If it doesn't, check to see if we were a dotted type ("Outer.Inner") and check to see if Outer is imported
    				else if (dotBaseTypeName != null && importName.endsWith(dotBaseTypeName)) {
    					// ... then look for Outer.Inner
    					IType importNestedType = javaProject.findType(importName + dotExtensionTypeName);
    					if (importNestedType != null) {
    						return importNestedType;
    					}
    				}
    			}
    		}

    		// Is this a java.lang.Xxx class that we get for free?
    		String javaLangTypeName = "java.lang" + dotTypeName;
    		IType javaLangType = javaProject.findType(javaLangTypeName);
    		if (javaLangType != null) {
    			return javaLangType;
    		}
    		
    		// What about an inner type of our own class?
    		String innerTypeName = declaringType.getFullyQualifiedName('.') + dotTypeName;
    		IType innerType = javaProject.findType(innerTypeName); 
    		if (innerType != null) {
    			return innerType;
    		}

    		// Are we declared in a package?
    		IPackageFragment declaringTypePackageFragment = declaringType.getPackageFragment();
    		if (declaringTypePackageFragment != null) {
    			// ... if so, is this name in our package, so it didn't need an import?
    			String samePackageTypeName = declaringTypePackageFragment.getElementName() + dotTypeName;
    			IType samePackageType = javaProject.findType(samePackageTypeName);
    			if (samePackageType != null) {
    				return samePackageType;
    			}
    		}
    		else {
    			// If we were in the default package, is that class in the default package too?
    			IType defaultPackageType = javaProject.findType(name);
    			if (defaultPackageType != null) {
    				return defaultPackageType;
    			}
    		}
    		
    		String slowResolvedTypeName = JavaModelUtil.getResolvedTypeName(refTypeSig, _type);
    		if (slowResolvedTypeName != null) {
    			IType slowResolvedType = javaProject.findType(slowResolvedTypeName);
    			if (slowResolvedType != null) {
    				return slowResolvedType;
    			}
    		}
    		
  			return null;
  		}
  		else {
  			// We were given an Lxxx; signature ... just look it up
  			String resolvedTypeName = Signature.toString(refTypeSig.substring(arrayCount));
  			IType resolvedType = javaProject.findType(resolvedTypeName);
  			return resolvedType;
  		}
  	}

    public IType getTypeForName(String typeName) throws JavaModelException {
      IType type;
      if ("void".equals(typeName) || (typeName != null && typeName.length() == 1)) {
        // ignore primitives
        type = null;
      }
      else {
        synchronized (_nextTypeCache) {
          type = _nextTypeCache.get(typeName);
        }
        if (type == null) {
        	type = resolveType(typeName, _type);
          if (type != null) {
            synchronized (_nextTypeCache) {
              _nextTypeCache.put(typeName, type);
            }
          }
        }
      }
      return type;
    }

    public List<IType> getSupertypes() throws JavaModelException {
      ITypeHierarchy typeHierarchy = SuperTypeHierarchyCache.getTypeHierarchy(_type);
      List<IType> types = new LinkedList<IType>();
      types.add(_type);
      for (IType type : typeHierarchy.getAllSupertypes(_type)) {
        types.add(type);
      }
      return types;
    }

    public List<IType> getSubtypesInProject(IJavaProject project) throws JavaModelException {
      ITypeHierarchy typeHierarchy = SubTypeHierarchyCache.getTypeHierarchyInProject(_type, project);
      List<IType> types = new LinkedList<IType>();
      IType[] subtypes = typeHierarchy.getAllSubtypes(_type);
      for (int subtypeNum = subtypes.length - 1; subtypeNum >= 0; subtypeNum--) {
        types.add(subtypes[subtypeNum]);
      }
      types.add(_type);
      return types;
    }
  }
}
