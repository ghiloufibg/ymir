package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.machine.Machine;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Every mutable field of a machine, found by reflection, so that a field added later is covered
 * without anybody thinking of it.
 */
final class MachineFields {
  private static final String PROJECT = "io.github.ghiloufibg.ymir.";

  /** Fields that nothing depends on between two steps of the hart. */
  private static final Set<String> SCRATCH =
      Set.of(
          "Hart.nextPc",
          "Hart.raw",
          "Hart.trapCause",
          "Hart.trapValue",
          "Hart.attentionNeeded",
          "Hart.paused",
          "Hart.listener",
          "PageTableWalker.leafLevel",
          "SoftFloat.raised",
          "Machine.interrupted");

  /** Derived from the content of RAM, or only informing listeners. */
  private static final Set<String> DERIVED =
      Set.of("DecodedPages", "FastInterpreter", "CompiledContext", "Compiler", "MemoryAccess");

  private interface Visitor {
    void visit(String name, Object owner, Field field) throws IllegalAccessException;
  }

  private MachineFields() {}

  /** Every value, named after its class and field, and numbered if there are several. */
  static Map<String, Object> read(final Machine machine) {
    final Map<String, Object> values = new TreeMap<>();
    walk(
        machine,
        (name, owner, field) -> {
          String unique = name;
          for (int i = 2; values.containsKey(unique); i++) {
            unique = name + " of object " + i;
          }
          values.put(unique, copy(field.get(owner)));
        });
    // The slot after x31 absorbs writes to x0. Nothing reads it, and compiled code leaves it alone.
    values.replaceAll(
        (name, value) ->
            name.startsWith("Hart.registers") ? ((List<?>) value).subList(0, 32) : value);
    return values;
  }

  /** The names of the fields that differ, which is easier to read than all the values. */
  static Set<String> differences(final Map<String, Object> a, final Map<String, Object> b) {
    final Set<String> names = new TreeSet<>(a.keySet());
    names.addAll(b.keySet());
    names.removeIf(name -> Objects.equals(a.get(name), b.get(name)));
    return names;
  }

  private static Object copy(final Object value) {
    if (value instanceof final Queue<?> queue) {
      return List.copyOf(queue);
    }
    if (value.getClass().isArray()) {
      final int length = Array.getLength(value);
      return IntStream.range(0, length).mapToObj(i -> Array.get(value, i)).toList();
    }
    return value;
  }

  /** Gives every field a random value, whether or not it makes sense. */
  static void scramble(final Machine machine, final Random random) {
    walk(
        machine,
        (name, owner, field) -> {
          final Object value = field.get(owner);
          if (value instanceof Queue<?>) {
            @SuppressWarnings("unchecked")
            final Queue<Byte> queue = (Queue<Byte>) value;
            for (int i = 0; i < 5; i++) {
              queue.add((byte) random.nextInt());
            }
          } else if (value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) {
              Array.set(value, i, randomValue(value.getClass().getComponentType(), random));
            }
          } else {
            field.set(owner, randomValue(field.getType(), random));
          }
        });
  }

  private static Object randomValue(final Class<?> type, final Random random) {
    if (type == long.class) {
      return random.nextLong();
    }
    if (type == int.class) {
      return random.nextInt();
    }
    if (type == byte.class) {
      return (byte) random.nextInt();
    }
    if (type == boolean.class) {
      return true; // False is the initial value, which would prove nothing.
    }
    throw new AssertionError("How to test a field of type " + type + "?");
  }

  private static void walk(final Machine machine, final Visitor visitor) {
    walk(machine, Collections.newSetFromMap(new IdentityHashMap<>()), visitor);
  }

  private static void walk(final Object object, final Set<Object> seen, final Visitor visitor) {
    if (!seen.add(object)) {
      return;
    }
    for (final Field field : fields(object.getClass())) {
      final String name = object.getClass().getSimpleName() + "." + field.getName();
      if (Modifier.isStatic(field.getModifiers()) || SCRATCH.contains(name)) {
        continue;
      }
      try {
        field.setAccessible(true);
        final Object value = field.get(object);
        final boolean constant = Modifier.isFinal(field.getModifiers());
        if (field.getType().isPrimitive()) {
          if (!constant) {
            visitor.visit(name, object, field);
          }
        } else if (value instanceof Queue<?> || (value != null && isPrimitiveArray(value))) {
          visitor.visit(name, object, field);
        } else {
          follow(value, seen, visitor);
        }
      } catch (final IllegalAccessException e) {
        throw new AssertionError(e);
      }
    }
  }

  private static List<Field> fields(final Class<?> type) {
    return Stream.<Class<?>>iterate(type, Objects::nonNull, Class::getSuperclass)
        .flatMap(declaring -> Stream.of(declaring.getDeclaredFields()))
        .toList();
  }

  private static boolean isPrimitiveArray(final Object value) {
    return value.getClass().isArray() && value.getClass().getComponentType().isPrimitive();
  }

  private static void follow(final Object value, final Set<Object> seen, final Visitor visitor) {
    if (value instanceof final Optional<?> optional) {
      follow(optional.orElse(null), seen, visitor);
    } else if (value instanceof final Collection<?> collection) {
      collection.forEach(element -> follow(element, seen, visitor));
    } else if (value != null
        && !(value instanceof MemorySegment)
        && !(value instanceof Enum<?>)
        && !value.getClass().isHidden()
        && value.getClass().getName().startsWith(PROJECT)
        && !DERIVED.contains(value.getClass().getSimpleName())) {
      walk(value, seen, visitor);
    }
  }
}
