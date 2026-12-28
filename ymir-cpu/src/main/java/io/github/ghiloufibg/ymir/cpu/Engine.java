package io.github.ghiloufibg.ymir.cpu;

/** How instructions are executed. The guest cannot tell the difference, except by its speed. */
public enum Engine {
  /** One instruction at a time, without shortcuts. */
  REFERENCE,
  /** The fast interpreter alone. */
  INTERPRETER,
  /** The fast interpreter, and Java bytecode for the code that runs often. */
  COMPILER,
  /** Compiles code on its first use, and waits for it. Slow, but tests all of the compiler. */
  EAGER_COMPILER
}
