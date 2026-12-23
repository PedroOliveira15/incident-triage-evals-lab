package dev.pedro.triage;

public record Decision(Runbook runbook, Reason reason) {
    public enum Reason {
        SUGGESTED, NEEDS_CONTEXT, INPUT_GUARD, MODEL_UNAVAILABLE, INVALID_MODEL_OUTPUT, BUSY
    }

    static Decision suggest(Runbook runbook) {
        return new Decision(runbook, runbook == Runbook.REVIEW ? Reason.NEEDS_CONTEXT : Reason.SUGGESTED);
    }

    static Decision review(Reason reason) {
        return new Decision(Runbook.REVIEW, reason);
    }

    public boolean failed() {
        return switch (reason) {
            case MODEL_UNAVAILABLE, INVALID_MODEL_OUTPUT, BUSY -> true;
            default -> false;
        };
    }
}
