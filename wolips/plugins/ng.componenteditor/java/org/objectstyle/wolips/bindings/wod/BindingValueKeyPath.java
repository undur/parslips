package org.objectstyle.wolips.bindings.wod;

import java.util.LinkedList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.objectstyle.wolips.bindings.utils.BindingReflectionUtils;
import org.objectstyle.wolips.bindings.wod.GenericTypeResolver.GenericType;
import org.objectstyle.wolips.locate.LocateException;

public class BindingValueKeyPath {
  private IJavaProject _javaProject;

  private IType _contextType;

  private String[] _bindingKeyNames;

  private BindingValueKey[] _bindingKeys;

  /**
   * What each of {@link #_bindingKeys} yields, type arguments included (same indexes; an entry is
   * null when unknown). Kept here rather than on the keys, which are shared between keypaths.
   */
  private GenericType[] _resolvedTypes;

  private String _originalKeyPath;

  private String _validKeyPath;

  private String _operator;

  private String _invalidKey;

  /** The type on which the invalid key was looked up — used by "did you mean?" to enumerate valid keys. */
  private IType _invalidKeyType;

  /** When the invalid key was looked up among a RouteKeys' constants: that class (for suggestions). */
  private IType _invalidConstantsClass;

  /** When the LAST key was looked up among a RouteKeys' constants: that class (for completion). */
  private IType _lastKeyConstantsClass;

  private boolean _valid;

  private boolean _nsCollection;

  private boolean _woComponent;

  private boolean _nsKVC;

  private boolean _ambiguous;

  private String _helperFunction;

  private TypeCache _cache;
  
  private Boolean _gettable;
  
  private Boolean _settable;

  public BindingValueKeyPath(String keyPath, IType contextType) throws JavaModelException {
    this(keyPath, contextType, contextType.getJavaProject(), new TypeCache());
  }

  public BindingValueKeyPath(String keyPath, ITypeOwner typeOwner) throws CoreException, LocateException {
    this(keyPath, typeOwner.getType(), typeOwner.getType().getJavaProject(), typeOwner.getCache());
  }

  public BindingValueKeyPath(String keyPath, IType contextType, TypeCache cache) throws JavaModelException {
    this(keyPath, contextType, contextType.getJavaProject(), cache);
  }

  public BindingValueKeyPath(String keyPath, IType contextType, IJavaProject javaProject, TypeCache cache) throws JavaModelException {
    _cache = cache;
    _javaProject = javaProject;
    _contextType = contextType;
    _valid = true;
    _originalKeyPath = keyPath;

    boolean isKeyPath = true;
    // short-circuit for booleans
    if (keyPath != null && keyPath.length() > 0) {
      char ch = keyPath.charAt(0);
      // short-circuit for quoted strings
      if (ch == '\"' || ch == '\'') {
        isKeyPath = false;
      }
      // short-circuit for numbers
      else if (Character.isDigit(ch)) {
        isKeyPath = false;
      }
    }

    if (isKeyPath) {
      String partialKeyPath;
      if (keyPath != null) {
        int pipeIndex = keyPath.indexOf('|');
        if (pipeIndex == -1) {
          partialKeyPath = keyPath;
        }
        else {
          partialKeyPath = keyPath.substring(0, pipeIndex);
          _helperFunction = keyPath.substring(pipeIndex + 1);
        }
      }
      else {
        partialKeyPath = "";
      }
  
      String[] bindingKeyNames;
      int atIndex = partialKeyPath.indexOf('@');
      if (atIndex != -1) {
        _operator = partialKeyPath.substring(atIndex + 1);
        partialKeyPath = partialKeyPath.substring(0, atIndex);
      }
      bindingKeyNames = partialKeyPath.split("\\.");
      
      boolean forceValid = false;
      if (bindingKeyNames.length > 0) {
        if (bindingKeyNames[bindingKeyNames.length - 1].endsWith("VALID")) {
          bindingKeyNames[bindingKeyNames.length - 1] = bindingKeyNames[bindingKeyNames.length - 1].replaceFirst("\\s*//\\s*VALID", "");
          forceValid = true;
        }
      }

      // Split tosses empty tokens, so we check to see if we're on the last
      // "." and fake an empty token in the list
      if (keyPath != null && keyPath.length() > 0 && keyPath.charAt(keyPath.length() - 1) == '.' && _operator == null && _helperFunction == null) {
        String[] bindingKeyNamesWithFinalBlank = new String[bindingKeyNames.length + 1];
        System.arraycopy(bindingKeyNames, 0, bindingKeyNamesWithFinalBlank, 0, bindingKeyNames.length);
        bindingKeyNamesWithFinalBlank[bindingKeyNamesWithFinalBlank.length - 1] = "";
        _bindingKeyNames = bindingKeyNamesWithFinalBlank;
      }
      else {
        _bindingKeyNames = bindingKeyNames;
      }

      if (BindingReflectionUtils.isBooleanValue(keyPath) || "null".equalsIgnoreCase(keyPath) || "nil".equalsIgnoreCase(keyPath)) {
        _ambiguous = false;
        _valid = true;
        _nsKVC = false;
        _woComponent = false;
        _nsCollection = false;
      }
      else {
        int invalidKeyNum = -1;
        IType currentType = _contextType;
        // The current type with its type arguments, handed from each key to the next.
        GenericType currentGenericType = GenericType.of(_contextType);
        List<BindingValueKey> bindingKeysList = new LinkedList<BindingValueKey>();
        List<GenericType> resolvedTypesList = new LinkedList<GenericType>();
        // Set while the current value is a wonder-slim RouteKeys: its keys are this class's
        // constants, not accessors (see RouteKeysSupport).
        IType constantsClass = null;
        for (int keyNum = 0; currentType != null && keyNum < _bindingKeyNames.length; keyNum++) {
          // we can't verify helper functions or @arrayOps

          if (constantsClass != null) {
            if (keyNum == _bindingKeyNames.length - 1) {
              _lastKeyConstantsClass = constantsClass;
            }
            org.eclipse.jdt.core.IField constant = org.objectstyle.wolips.bindings.utils.RouteKeysSupport.constant(constantsClass, _bindingKeyNames[keyNum], cache);
            if (constant == null) {
              _valid = false;
              invalidKeyNum = keyNum;
              _invalidKeyType = constantsClass;
              _invalidConstantsClass = constantsClass;
              currentType = null;
              continue;
            }
            _gettable = Boolean.TRUE;
            BindingValueKey bindingKey = new BindingValueKey(_bindingKeyNames[keyNum], constant.getDeclaringType(), constant, javaProject, cache);
            currentGenericType = bindingKey.resolveType(currentGenericType);
            bindingKeysList.add(bindingKey);
            resolvedTypesList.add(currentGenericType);
            // A constant can itself be a RouteKeys (RouteKeys web = RouteKeys.of( Web.class )).
            constantsClass = org.objectstyle.wolips.bindings.utils.RouteKeysSupport.constantsClass(constant);
            if (constantsClass != null) {
              currentGenericType = GenericType.of(constantsClass);
            }
            currentType = currentGenericType == null ? null : currentGenericType.type();
            continue;
          }

          boolean keyAccessible = false;
          List<BindingValueKey> bindingAccessorKeys = cache.getBindingValueAccessorKeys(javaProject, currentType, _bindingKeyNames[keyNum]);
          if (bindingAccessorKeys.isEmpty() && keyNum == _bindingKeyNames.length - 1) {
            _gettable = Boolean.FALSE;
            List<BindingValueKey> bindingMutatorKeys = cache.getBindingValueMutatorKeys(javaProject, currentType, _bindingKeyNames[keyNum]);
            if (!bindingMutatorKeys.isEmpty()) {
              keyAccessible = true;
              _settable = Boolean.TRUE;
              BindingValueKey bindingKey = bindingMutatorKeys.get(0);
              bindingKeysList.add(bindingKey);
              resolvedTypesList.add(null);
              currentType = null;
              currentGenericType = null;
            }
          }
          else if (!bindingAccessorKeys.isEmpty()) {
            keyAccessible = true;
            _gettable = Boolean.TRUE;
            // NTS: Deal with multiple matches ...
            BindingValueKey bindingKey = bindingAccessorKeys.get(0);
            currentGenericType = bindingKey.resolveType(currentGenericType);
            bindingKeysList.add(bindingKey);
            resolvedTypesList.add(currentGenericType);
            currentType = currentGenericType == null ? null : currentGenericType.type();
            // An accessor answering a RouteKeys: the next key is one of its class's constants.
            IType routeKeysClass = org.objectstyle.wolips.bindings.utils.RouteKeysSupport.constantsClass(bindingKey.getBindingMember());
            if (routeKeysClass != null) {
              constantsClass = routeKeysClass;
              currentType = routeKeysClass;
              currentGenericType = GenericType.of(routeKeysClass);
            }
          }
          
          if (!keyAccessible) {
            // Remember the type where resolution failed — used for
            // "did you mean?" suggestions via StringDistance.
            _invalidKeyType = currentType;

            // NOTE: BindingReflectionUtils.isNSKeyValueCoding() is a deprecated
            // stub that always returns false (ng-objects does not use
            // NSKeyValueCoding type detection). So in practice this branch — and
            // the downstream "missing NSKVC" severity wiring — fires ONLY for the
            // java.lang.Object case below: untyped / Object-returning keypaths,
            // where we can't statically know the key is invalid. It is NOT dead:
            // java.lang.Object-typed keys are common. The NSKVC half is vestigial.
            if (BindingReflectionUtils.isNSKeyValueCoding(currentType, cache) || "java.lang.Object".equals(currentType.getFullyQualifiedName())) {
              _nsKVC = true;
              if (BindingReflectionUtils.isNSCollection(currentType, cache)) {
                _nsCollection = true;
                _ambiguous = true;
                invalidKeyNum = keyNum;
                currentType = null;
              }
              else if (BindingReflectionUtils.isWOComponent(currentType, cache)) {
                _woComponent = true;
                _ambiguous = true;
                invalidKeyNum = keyNum;
                currentType = null;
              }
              else {
                _ambiguous = true;
                invalidKeyNum = keyNum;
                currentType = null;
              }
            }
            else {
              _valid = false;
              invalidKeyNum = keyNum;
              currentType = null;
            }
          }
        }
        
        if (forceValid) {
          _valid = true;
        }
        // Build the part of the keypath that is valid and the key that is invalid for error reporting ...
        else if (invalidKeyNum != -1) {
          StringBuffer validKeyPathBuffer = new StringBuffer();
          if (invalidKeyNum > 0) {
            for (int keyNum = 0; keyNum < invalidKeyNum; keyNum++) {
              validKeyPathBuffer.append(_bindingKeyNames[keyNum]);
              validKeyPathBuffer.append(".");
            }
            validKeyPathBuffer.setLength(validKeyPathBuffer.length() - 1);
          }
          _validKeyPath = validKeyPathBuffer.toString();
          _invalidKey = _bindingKeyNames[invalidKeyNum];
        }

        _bindingKeys = bindingKeysList.toArray(new BindingValueKey[bindingKeysList.size()]);
        _resolvedTypes = resolvedTypesList.toArray(new GenericType[resolvedTypesList.size()]);
      }

      // ... I have no idea why this was here.  I wish I had commented it originally
      //if (!_valid) {
      //_valid = _bindingKeyNames.length == 1;
      //}
    }
  }

  public String getOriginalKeyPath() {
    return _originalKeyPath;
  }

  public String getOperator() {
    return _operator;
  }

  public boolean isWOComponent() {
    return _woComponent;
  }

  public boolean isNSKeyValueCoding() {
    return _nsKVC;
  }

  public boolean isNSCollection() {
    return _nsCollection;
  }

  public String getValidKeyPath() {
    return _validKeyPath;
  }

  public String getInvalidKey() {
    return _invalidKey;
  }

  /**
   * Returns the type on which the invalid key was looked up, or null if the
   * keypath resolved successfully.  Used by "did you mean?" suggestions to
   * enumerate the valid keys on the failing type.
   */
  /** The RouteKeys constants class the invalid key was looked up in, or null when it was an ordinary lookup. */
  public IType getInvalidConstantsClass() {
    return _invalidConstantsClass;
  }

  public IType getInvalidKeyType() {
    return _invalidKeyType;
  }

  public String getHelperFunction() {
    return _helperFunction;
  }

  public boolean isAmbiguous() {
    return _ambiguous;
  }

  public boolean isValid() {
    return _valid;
  }

  /** Currently unused — retained for potential future use (richer binding validation). */
  public boolean isGettable() {
    boolean gettable = false;
    if (_gettable != null) {
      gettable = _gettable.booleanValue();
    }
    else {
      gettable = isValid();
    }
    return gettable;
  }
  
  /**
   * Whether a value can be pushed back through this keypath (its last key has a field or a
   * mutator). Used by /keypath and by the push-back check on synchronizing components.
   */
  public boolean isSettable() throws JavaModelException {
    boolean settable = false;
    if (_settable != null) {
      settable = _settable.booleanValue();
    }
    else {
      BindingValueKey lastBindingKey = getLastBindingKey();
      if (lastBindingKey != null) {
        IMember bindingMember = lastBindingKey.getBindingMember();
        if (bindingMember instanceof IField) {
          settable = true;
        }
        else if (bindingMember instanceof IMethod) {
          IType declaringType = bindingMember.getDeclaringType();
          List<BindingValueKey> bindingKeys = _cache.getBindingValueMutatorKeys(_javaProject, declaringType, lastBindingKey.getBindingName());
          if (!bindingKeys.isEmpty()) {
            settable = true;
          }
        }
      }
    }
    return settable;
  }
  
  public String getLastBindingKeyName() {
    String lastBindingKeyName;
    if (_bindingKeyNames != null && _bindingKeyNames.length > 0) {
      lastBindingKeyName = _bindingKeyNames[_bindingKeyNames.length - 1];
    }
    else {
      lastBindingKeyName = null;
    }
    return lastBindingKeyName;
  }

  private String getNextToLastBindingKeyName() {
    String nextToLastBindingKeyName;
    if (_bindingKeyNames.length > 1) {
      nextToLastBindingKeyName = _bindingKeyNames[_bindingKeyNames.length - 2];
    }
    else {
      nextToLastBindingKeyName = null;
    }
    return nextToLastBindingKeyName;
  }

  /**
   * The resolved keys, one per segment that resolved; empty — never null — for a literal
   * (true/false/null/nil, a quoted string, a number), which has no keys. Null here made every
   * caller that iterated it fail on {@code $false}.
   */
  public BindingValueKey[] getBindingKeys() {
    return _bindingKeys == null ? new BindingValueKey[0] : _bindingKeys;
  }
  
  public boolean exists() {
    return getLastBindingKey() != null;
  }
  
  public boolean isSingleKey() {
    return getLength() == 1;
  }
  
  public boolean canAddKey() {
    return isValid() && !exists() && isSingleKey();
  }
  
  public BindingValueKey getLastBindingKey() {
    BindingValueKey lastBindingKey;
    if (_bindingKeys != null && _bindingKeys.length > 0) {
      lastBindingKey = _bindingKeys[_bindingKeys.length - 1];
    }
    else {
      lastBindingKey = null;
    }
    return lastBindingKey;
  }

  /** The type the last key yields (generics resolved), or the context type for a keypath without keys. */
  public IType getLastType() throws JavaModelException {
    if (getLastBindingKey() == null) {
      return _contextType;
    }
    return typeYieldedByKey(_bindingKeys.length - 1);
  }

  /**
   * The type the last key is looked up on: the context type for a single key, else what the
   * previous key yields (generics resolved).
   */
  public IType getTypeBeforeLastKey() {
    if (_bindingKeys == null || _bindingKeys.length < 2) {
      return _contextType;
    }
    return typeYieldedByKey(_bindingKeys.length - 2);
  }

  /** What the key at {@code index} yields, as resolved while walking the keypath; null when unknown. */
  private IType typeYieldedByKey(int index) {
    final GenericType resolved = _resolvedTypes[index];
    return resolved == null ? null : resolved.type();
  }

  public List<BindingValueKey> getPartialMatchesForLastBindingKey(boolean allowInheritanceDuplicates) throws JavaModelException {
    List<BindingValueKey> bindingKeysList = null;
    if (_helperFunction != null) {
      // if there's a helper function, we can't do completion
    }
    else if (_operator != null) {
      bindingKeysList = BindingReflectionUtils.getBindingKeys(_javaProject, getLastType(), "@" + _operator, false, BindingReflectionUtils.ACCESSORS_ONLY, allowInheritanceDuplicates, _cache);
    }
    else if (_lastKeyConstantsClass != null) {
      // The last key is looked up among a RouteKeys' constants ($routes.bo…): offer them.
      bindingKeysList = new LinkedList<BindingValueKey>();
      String partial = getLastBindingKeyName().toLowerCase();
      for (org.eclipse.jdt.core.IField constant : org.objectstyle.wolips.bindings.utils.RouteKeysSupport.constants(_lastKeyConstantsClass, _cache)) {
        if (constant.getElementName().toLowerCase().startsWith(partial)) {
          bindingKeysList.add(new BindingValueKey(constant.getElementName(), constant.getDeclaringType(), constant, _javaProject, _cache));
        }
      }
    }
    else if (_bindingKeys == null) {
      bindingKeysList = BindingReflectionUtils.getBindingKeys(_javaProject, getLastType(), _originalKeyPath, false, BindingReflectionUtils.ACCESSORS_ONLY, allowInheritanceDuplicates, _cache);
    }
    else {
      String partialBindingKeyName = getLastBindingKeyName();
      // The key before the partial one: when every name resolved to a key the partial name is the
      // last key itself, so its receiver is the key before it; otherwise the partial name didn't
      // resolve and its receiver is the last key that did.
      int receiverKeyIndex = (_bindingKeyNames.length == _bindingKeys.length) ? _bindingKeys.length - 2 : _bindingKeys.length - 1;

      IType lastType;
      if (receiverKeyIndex < 0) {
        lastType = _contextType;
      }
      else {
        lastType = typeYieldedByKey(receiverKeyIndex);
      }

      if (lastType != null) {
        // Jump forward to the last '.' and look for valid "get" method
        // completion proposals based on the partial token
        bindingKeysList = BindingReflectionUtils.getBindingKeys(_javaProject, lastType, partialBindingKeyName, false, BindingReflectionUtils.ACCESSORS_ONLY, allowInheritanceDuplicates, _cache);
      }
    }
    return bindingKeysList;
  }

  public int getLength() {
    return _bindingKeyNames == null ? 1 : _bindingKeyNames.length;
  }
}
