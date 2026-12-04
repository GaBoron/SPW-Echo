package dev.gaboron.echo;

import java.util.List;
import java.util.Map;

/** Sanitized, immutable facts passed from optional host adapters to the history writer. */
record HostObservation(String type, String source, String resource, String related, Map<String, String> fields,
                       boolean snapshot) {
    HostObservation {
        fields = Map.copyOf(fields);
    }

    static HostObservation snapshot(String type, String source, String resource, Map<String, String> fields) {
        return new HostObservation(type, source, resource, null, fields, true);
    }

    static HostObservation action(String type, String source, String resource, String related, Map<String, String> fields) {
        return new HostObservation(type, source, resource, related, fields, false);
    }

    record Queue(String mode, int normalIndex, int randomIndex, boolean ready,
                 List<Entry> normal, List<Entry> random) {
        Queue {
            normal = List.copyOf(normal);
            random = List.copyOf(random);
        }
    }

    record Entry(int id, String resource) {}

    record Sample(List<HostObservation> facts, Queue queue) {
        Sample {
            facts = List.copyOf(facts);
        }
    }
}
