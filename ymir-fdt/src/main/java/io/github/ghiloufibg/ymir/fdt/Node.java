package io.github.ghiloufibg.ymir.fdt;

import java.util.List;

/** A device tree node. The root has an empty name. */
public record Node(String name, List<Property> properties, List<Node> children) {
  public Node {
    properties = List.copyOf(properties);
    children = List.copyOf(children);
  }

  public static Node of(final String name, final Property... properties) {
    return new Node(name, List.of(properties), List.of());
  }

  public Node with(final Node... newChildren) {
    return new Node(name, properties, List.of(newChildren));
  }
}
