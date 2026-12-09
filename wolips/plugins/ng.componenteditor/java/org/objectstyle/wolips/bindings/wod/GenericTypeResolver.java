package org.objectstyle.wolips.bindings.wod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeParameter;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;

/**
 * Works out the type a field or method yields when it's read through a particular receiver, with
 * the receiver's type arguments substituted the way the Java compiler would.
 *
 * <p>Given {@code class EmployeePage extends EditPage<Employee>}, {@code class EditPage<U> extends
 * ViewPage<U>} and {@code class ViewPage<E> { E selectedObject() }}, reading {@code selectedObject}
 * on {@code EmployeePage} yields {@code Employee}: the resolver walks the supertype chain from the
 * receiver to the member's declaring class, carrying each class's type arguments into its supertype's
 * parameters ({@code U = Employee}, then {@code E = U = Employee}). The walk covers superclasses and
 * interfaces, any depth, and doesn't depend on the type variables having the same names.
 *
 * <p>The receiver's own type arguments matter when the receiver is the previous hop of a keypath:
 * {@code holder.value}, where {@code holder} returns {@code Holder<Employee>} and {@code value} is
 * {@code T}. A {@link GenericType} carries those arguments from one hop to the next.
 *
 * <p>Everything works from JDT's type signatures (no AST, no bindings), which is cheap enough to run
 * per keystroke and keeps nothing heavyweight alive. Two signature dialects appear: binary types
 * (jars) give resolved names ({@code Ljava.util.List<TE;>;}) and mark type variables with {@code T};
 * source types give names as written ({@code QList<QE;>;}), where a type variable looks like any other
 * simple name. A source name is therefore taken to be a type variable exactly when it names one of
 * the type parameters in scope.
 *
 * <p>Whatever can't be determined resolves to {@code null}, which callers treat as "unknown type":
 * validation stays silent and completion offers nothing, rather than guessing. That includes a type
 * variable nothing binds (the component class is itself generic, or extends a raw type) and a
 * method's own type parameters ({@code <T> T get(Class<T>)}).
 */
public final class GenericTypeResolver {

	/**
	 * A type with its type arguments resolved: {@code List<Employee>} is {@code List} with one argument
	 * {@code Employee}. An argument is null when it couldn't be resolved ({@code List<?>}, an unbound
	 * type variable). Arrays are represented by their element type, as the keypath machinery always has.
	 */
	public record GenericType(IType type, List<GenericType> arguments) {

		/** A type with no (known) type arguments: a non-generic class, or a raw use of a generic one. */
		public static GenericType of(IType type) {
			return type == null ? null : new GenericType(type, List.of());
		}
	}

	/** Bounds the supertype walk; real hierarchies are a handful of levels, this only guards against cycles in broken code. */
	private static final int MAX_SUPERTYPES_VISITED = 256;

	private GenericTypeResolver() {
	}

	/**
	 * The type {@code member} yields when read on {@code receiver}.
	 *
	 * @param receiver the type the member is looked up on, with its type arguments when known; null
	 *        for no receiver information (the member's type is then resolved without substitution)
	 * @param member a field (its type) or a method (its return type); null yields null
	 * @param cache resolves type names in the context of the type they're written in
	 * @return the resolved type, or null when it can't be determined (including primitives and void)
	 */
	public static GenericType memberType(GenericType receiver, IMember member, TypeCache cache) throws JavaModelException {
		if (member == null) {
			return null;
		}
		final IType declaringType = member.getDeclaringType();
		if (declaringType == null) {
			return null;
		}
		final String signature = member instanceof IMethod method ? method.getReturnType() : ((IField) member).getTypeSignature();

		final Map<String, GenericType> variables = new HashMap<>(typeArgumentsOf(declaringType, receiver, cache));
		final Set<String> variablesInScope = typeParameterNames(declaringType);

		// A method's own type parameters shadow the class's, and nothing at the call site binds them
		// (KVC passes no arguments), so they stay unknown.
		if (member instanceof IMethod method) {
			for (ITypeParameter parameter : method.getTypeParameters()) {
				variables.put(parameter.getElementName(), null);
				variablesInScope.add(parameter.getElementName());
			}
		}
		return resolve(signature, declaringType, variables, variablesInScope, cache);
	}

	/**
	 * The values of {@code target}'s type parameters as seen from {@code receiver}: walks the
	 * supertypes breadth-first from the receiver until it reaches {@code target}, substituting along
	 * the way. Empty when {@code target} is not generic, isn't a supertype of the receiver, or is
	 * reached only through a raw type.
	 */
	static Map<String, GenericType> typeArgumentsOf(IType target, GenericType receiver, TypeCache cache) throws JavaModelException {
		if (target.getTypeParameters().length == 0 || receiver == null || receiver.type() == null) {
			return Map.of();
		}
		final Map<String, GenericType> receiverArguments = bind(receiver);
		if (sameType(receiver.type(), target)) {
			return receiverArguments;
		}

		record Step(IType type, Map<String, GenericType> arguments) {
		}

		final Deque<Step> queue = new ArrayDeque<>();
		final Set<String> visited = new HashSet<>();
		queue.add(new Step(receiver.type(), receiverArguments));
		visited.add(receiver.type().getFullyQualifiedName('.'));

		while (!queue.isEmpty() && visited.size() < MAX_SUPERTYPES_VISITED) {
			final Step step = queue.poll();
			final Set<String> stepVariables = typeParameterNames(step.type());
			for (String supertypeSignature : supertypeSignatures(step.type())) {
				final GenericType supertype = resolve(supertypeSignature, step.type(), step.arguments(), stepVariables, cache);
				if (supertype == null || supertype.type() == null) {
					continue;
				}
				final Map<String, GenericType> supertypeArguments = bind(supertype);
				if (sameType(supertype.type(), target)) {
					return supertypeArguments;
				}
				if (visited.add(supertype.type().getFullyQualifiedName('.'))) {
					queue.add(new Step(supertype.type(), supertypeArguments));
				}
			}
		}
		return Map.of();
	}

	/**
	 * Resolves a type signature written in {@code context}, substituting {@code variables}.
	 *
	 * @param variablesInScope the type variable names visible in {@code context}: a source signature's
	 *        simple name is a type variable exactly when it's one of these
	 */
	static GenericType resolve(String signature, IType context, Map<String, GenericType> variables, Set<String> variablesInScope, TypeCache cache) throws JavaModelException {
		if (signature == null) {
			return null;
		}
		final String elementSignature = Signature.getElementType(signature);
		switch (Signature.getTypeSignatureKind(elementSignature)) {
			case Signature.TYPE_VARIABLE_SIGNATURE:
				return variables.get(Signature.toString(elementSignature));
			case Signature.WILDCARD_TYPE_SIGNATURE:
				// ? extends X is as good as X for reading; ? and ? super X say nothing useful.
				if (elementSignature.charAt(0) == Signature.C_EXTENDS) {
					return resolve(elementSignature.substring(1), context, variables, variablesInScope, cache);
				}
				return null;
			case Signature.CLASS_TYPE_SIGNATURE:
				return resolveClass(elementSignature, context, variables, variablesInScope, cache);
			default:
				// Primitives, void, captures and intersections: not a type keys can be looked up on.
				return null;
		}
	}

	private static GenericType resolveClass(String signature, IType context, Map<String, GenericType> variables, Set<String> variablesInScope, TypeCache cache) throws JavaModelException {
		final String erasure = Signature.getTypeErasure(signature);
		if (erasure.charAt(0) == Signature.C_UNRESOLVED) {
			final String name = Signature.getSignatureSimpleName(erasure);
			if (variablesInScope.contains(name)) {
				return variables.get(name);
			}
		}
		final IType type = cache.getTypeForNameInType(erasure, context);
		if (type == null) {
			return null;
		}
		final List<GenericType> arguments = new ArrayList<>();
		for (String argument : Signature.getTypeArguments(signature)) {
			arguments.add(resolve(argument, context, variables, variablesInScope, cache));
		}
		return new GenericType(type, arguments);
	}

	/** The type's parameters mapped to its arguments; empty for a raw use (or a mismatched count). */
	private static Map<String, GenericType> bind(GenericType generic) throws JavaModelException {
		final ITypeParameter[] parameters = generic.type().getTypeParameters();
		if (parameters.length == 0 || parameters.length != generic.arguments().size()) {
			return Map.of();
		}
		final Map<String, GenericType> bound = new HashMap<>();
		for (int i = 0; i < parameters.length; i++) {
			bound.put(parameters[i].getElementName(), generic.arguments().get(i));
		}
		return bound;
	}

	private static List<String> supertypeSignatures(IType type) throws JavaModelException {
		final List<String> signatures = new ArrayList<>();
		final String superclass = type.getSuperclassTypeSignature();
		if (superclass != null) {
			signatures.add(superclass);
		}
		signatures.addAll(List.of(type.getSuperInterfaceTypeSignatures()));
		return signatures;
	}

	private static Set<String> typeParameterNames(IType type) throws JavaModelException {
		final Set<String> names = new HashSet<>();
		for (ITypeParameter parameter : type.getTypeParameters()) {
			names.add(parameter.getElementName());
		}
		return names;
	}

	/** Compares by name: the same class can reach us as different handles (source and binary, two projects). */
	private static boolean sameType(IType a, IType b) {
		return a.getFullyQualifiedName('.').equals(b.getFullyQualifiedName('.'));
	}
}
