/** Once disabled, do not reuse stale draft KV until the next prompt. */
final class DraftGuard {
    private int trials,hits;
    private boolean enabled=true;
    boolean keepDraft(int committed) {
        if (committed<1 || committed>8) throw new IllegalArgumentException("committed");
        if (!enabled) return false;
        trials++;
        hits+=committed-1;
        // The measured 8-row target costs ~145 ms. Draft overhead is ~43 ms.
        // Require two additional tokens per six rounds after initial exploration.
        if (trials==6) {
            enabled=hits>=2;
            trials=hits=0;
        }
        return enabled;
    }
}
