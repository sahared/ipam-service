package com.sahared.ipam.cli.output;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Iterator;
import java.util.Map;

/** Pretty-prints API JSON as either raw JSON or a compact human-readable form. */
public final class OutputWriter {

    private final OutputFormat format;
    private final PrintStream stdout;
    private final ObjectMapper mapper;

    public OutputWriter(OutputFormat format) {
        this(format, System.out);
    }

    public OutputWriter(OutputFormat format, PrintStream stdout) {
        this.format = format;
        this.stdout = stdout;
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .enable(SerializationFeature.INDENT_OUTPUT)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public void write(JsonNode node) throws IOException {
        if (format == OutputFormat.json) {
            stdout.println(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node));
            return;
        }
        writeText(node, 0);
    }

    private void writeText(JsonNode node, int indent) {
        String pad = "  ".repeat(indent);
        if (node == null || node.isNull()) {
            stdout.println(pad + "(null)");
            return;
        }
        if (node.isArray()) {
            if (node.isEmpty()) {
                stdout.println(pad + "(empty)");
                return;
            }
            int i = 0;
            for (JsonNode child : node) {
                stdout.println(pad + "[" + i++ + "]");
                writeText(child, indent + 1);
            }
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode value = entry.getValue();
                if (value.isValueNode()) {
                    stdout.println(pad + entry.getKey() + ": " + value.asText());
                } else {
                    stdout.println(pad + entry.getKey() + ":");
                    writeText(value, indent + 1);
                }
            }
            return;
        }
        stdout.println(pad + node.asText());
    }
}
