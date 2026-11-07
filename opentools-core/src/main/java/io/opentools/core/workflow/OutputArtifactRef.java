package io.opentools.core.workflow;

/**
 * One artifact produced on a named output port.
 *
 * @param port output port identifier
 * @param title display title
 * @param path artifact path
 * @param mediaType MIME type
 */
public record OutputArtifactRef(String port, String title, String path, String mediaType) {
}
