package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.List;
import java.util.Objects;

/** Android-free detail page content for one tapped graph block or connection arrow. */
public record GraphDetailPage(
    String targetId,
    GraphDetailTargetType targetType,
    String typeLabel,
    String title,
    String subtitle,
    GraphState state,
    EndpointHealth health,
    List<GraphDetailSection> sections,
    String linksTitle,
    List<GraphDetailLink> links) {

  public GraphDetailPage {
    targetId = requireText(targetId, "targetId");
    Objects.requireNonNull(targetType, "targetType");
    typeLabel = requireText(typeLabel, "typeLabel");
    title = requireText(title, "title");
    Objects.requireNonNull(subtitle, "subtitle");
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(health, "health");
    sections = validatedSections(sections);
    linksTitle = requireText(linksTitle, "linksTitle");
    links = validatedLinks(links);
  }

  private static List<GraphDetailSection> validatedSections(List<GraphDetailSection> sections) {
    Objects.requireNonNull(sections, "sections");
    for (GraphDetailSection section : sections) {
      Objects.requireNonNull(section, "section");
    }
    return List.copyOf(sections);
  }

  private static List<GraphDetailLink> validatedLinks(List<GraphDetailLink> links) {
    Objects.requireNonNull(links, "links");
    for (GraphDetailLink link : links) {
      Objects.requireNonNull(link, "link");
    }
    return List.copyOf(links);
  }

  private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
  }
}
