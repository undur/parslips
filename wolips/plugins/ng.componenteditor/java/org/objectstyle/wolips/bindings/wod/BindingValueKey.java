package org.objectstyle.wolips.bindings.wod;

import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.objectstyle.wolips.bindings.wod.GenericTypeResolver.GenericType;

public class BindingValueKey implements Comparable<BindingValueKey> {
  private String _bindingName;

  private IMember _bindingMember;

  private IType _bindingDeclaringType;

  private IType _nextType;

  private TypeCache _cache;
  
  /** Whether {@link #_nextType} holds the answer (which may be null: a primitive, or an unknown type). */
  private boolean _nextTypeResolved;

  protected IJavaProject _javaProject;
  
  public BindingValueKey(String bindingName, IType bindingDeclaringType, IMember bindingMember, IJavaProject javaProject, TypeCache cache) {
    _bindingName = bindingName;
    _bindingMember = bindingMember;
    _bindingDeclaringType = bindingDeclaringType;
    _javaProject = javaProject;
    _cache = cache;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof BindingValueKey && compareTo((BindingValueKey) o) == 0;
  }

  @Override
  public int hashCode() {
    return (_bindingName == null) ? 0 : _bindingName.hashCode();
  }

  public int compareTo(BindingValueKey o) {
    return (o == null) ? -1 : (_bindingName == null) ? ((o._bindingName == null) ? 0 : 1) : _bindingName.compareTo(o._bindingName);
  }

  public IType getDeclaringType() {
    return (_bindingMember == null) ? null : _bindingMember.getDeclaringType();
  }

  public String getBindingName() {
    return _bindingName;
  }

  public IMember getBindingMember() {
    return _bindingMember;
  }

  /**
   * The type this key yields when nothing is known about its receiver's type arguments: the member's
   * type, with type variables substituted from the supertype chain of the type it was found on
   * ({@code EmployeePage extends EditPage<Employee>} makes an inherited {@code E selectedObject()}
   * yield {@code Employee}). Cached: the answer depends only on this key.
   */
  public IType getNextType() throws JavaModelException {
    if (!_nextTypeResolved) {
      final GenericType resolved = resolveType(GenericType.of(_bindingDeclaringType));
      _nextType = resolved == null ? null : resolved.type();
      _nextTypeResolved = true;
    }
    return _nextType;
  }

  /**
   * The type this key yields when read on {@code receiver}, type arguments included, so a keypath
   * can hand it on to its next key: {@code holder.value}, where {@code holder} returns
   * {@code Holder<Employee>}, resolves {@code value}'s {@code T} to {@code Employee}.
   *
   * <p>Not cached on the key: keys are shared between keypaths (they're cached per type), and the
   * same key yields different types on differently parameterized receivers.
   *
   * @param receiver the previous key's resolved type, or the component's type for a first key; used
   *        only when it's the type this key was found on, else this key's own type stands in
   */
  public GenericType resolveType(GenericType receiver) throws JavaModelException {
    GenericType effectiveReceiver = receiver;
    if (receiver == null || receiver.type() == null || _bindingDeclaringType == null
        || !receiver.type().getFullyQualifiedName('.').equals(_bindingDeclaringType.getFullyQualifiedName('.'))) {
      effectiveReceiver = GenericType.of(_bindingDeclaringType);
    }
    return GenericTypeResolver.memberType(effectiveReceiver, _bindingMember, _cache);
  }

  public boolean isLeaf() throws JavaModelException {
    boolean isLeaf = false;
    IType nextType = getNextType();
    if (nextType != null) {
      String name = nextType.getFullyQualifiedName();
      if ("java.lang.String".equals(name) || "java.lang.Object".equals(name)) {
        isLeaf = true;
      }
    }
    else {
      isLeaf = true;
    }
    return isLeaf;
  }

  @Override
  public String toString() {
    return "[BindingKey: bindingName = " + _bindingName + "; bindingMember = " + _bindingMember + "]";
  }
}
