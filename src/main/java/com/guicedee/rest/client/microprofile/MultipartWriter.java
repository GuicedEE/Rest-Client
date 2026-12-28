// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.ext.MessageBodyWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Writes a list of entity parts as multipart/form-data. The boundary is taken from the media type, or created. */
final class MultipartWriter implements MessageBodyWriter<List<EntityPart>> {
    @Override
    public boolean isWriteable(Class<?> type, Type g, Annotation[] a, MediaType m) {
        if (!List.class.isAssignableFrom(type) || m == null || !"multipart".equalsIgnoreCase(m.getType())) return false;
        return g instanceof ParameterizedType parameterized && parameterized.getActualTypeArguments().length == 1
                && parameterized.getActualTypeArguments()[0] == EntityPart.class;
    }

    @Override
    public long getSize(List<EntityPart> parts, Class<?> type, Type g, Annotation[] a, MediaType m) {
        return -1;
    }

    @Override
    public void writeTo(List<EntityPart> parts, Class<?> type, Type g, Annotation[] a, MediaType m,
                        MultivaluedMap<String, Object> headers, OutputStream out) throws IOException {
        String boundary = m.getParameters().get("boundary");
        if (boundary == null) {
            boundary = "guiced-" + UUID.randomUUID();
            headers.putSingle("Content-Type", new MediaType(m.getType(), m.getSubtype(),
                    java.util.Map.of("boundary", boundary)));
        }
        for (EntityPart part : parts) {
            StringBuilder head = new StringBuilder("--").append(boundary).append("\r\n");
            head.append("Content-Disposition: form-data; name=\"").append(part.getName()).append('"');
            part.getFileName().ifPresent(name -> head.append("; filename=\"").append(name).append('"'));
            head.append("\r\n");
            MediaType partType = part.getMediaType();
            head.append("Content-Type: ").append(partType == null ? MediaType.TEXT_PLAIN : partType).append("\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));
            try (var content = part.getContent()) {
                content.transferTo(out);
            }
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
