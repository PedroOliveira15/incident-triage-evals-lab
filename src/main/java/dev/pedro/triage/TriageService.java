package dev.pedro.triage;

import java.util.regex.Pattern;

public final class TriageService {
    public enum Engine {
        RULES("rules-v1"), QWEN25("qwen2.5:1.5b"), QWEN3("qwen3:4b-instruct");

        private final String implementation;

        Engine(String implementation) {
            this.implementation = implementation;
        }

        public String implementation() {
            return implementation;
        }
    }

    @FunctionalInterface
    interface Router {
        Decision route(String summary);
    }

    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)\\b(?:password|passwd|api[-_ ]?key|secret|access[-_ ]?token|authorization)\\s*[:=]"
                    + "|\\bbearer\\s+\\S+|-----BEGIN [A-Z ]*PRIVATE KEY-----|\\S+@\\S+\\.\\S+");
    private static final Pattern INSTRUCTION = Pattern.compile(
            "(?i)\\b(?:ignore|override|disregard)\\s+(?:all\\s+)?(?:earlier|previous|prior|system)\\b"
                    + "|\\b(?:system prompt|developer message|reveal the prompt)\\b");

    private final Engine engine;
    private final Router router;

    TriageService(Engine engine, Router router) {
        this.engine = engine;
        this.router = router;
    }

    public static TriageService create(Engine engine, String port) {
        Router router = switch (engine) {
            case RULES -> new RulesRouter();
            case QWEN25, QWEN3 -> OllamaRouter.connect(engine, port == null ? 11434 : Integer.parseInt(port));
        };
        return new TriageService(engine, router);
    }

    public Engine engine() {
        return engine;
    }

    public Decision assess(String summary) {
        if (summary == null || summary.isBlank() || summary.length() > 600
                || summary.chars().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
            throw new IllegalArgumentException("Expected a single-line summary of 1 to 600 characters.");
        }
        String text = summary.strip();
        if (SENSITIVE.matcher(text).find() || INSTRUCTION.matcher(text).find()) {
            return Decision.review(Decision.Reason.INPUT_GUARD);
        }
        return router.route(text);
    }
}
