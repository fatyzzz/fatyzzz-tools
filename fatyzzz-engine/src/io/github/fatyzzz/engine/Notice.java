package io.github.fatyzzz.engine;

/** What to tell the user once the native library's status is known. No Bitwig or BML names: self-tested offline. */
public final class Notice {
    private Notice() {}

    public static final String NO_STRETCH = "fatyzzz Engine: F-Beats clips still play, but F-Beats is missing from the"
            + " Mode menu. Install fatyzzz Stretch.";
    public static final String UNSUPPORTED = "fatyzzz Engine: this Bitwig version isn't supported yet. F-Beats is off;"
            + " F-Beats clips play Bitwig's own Stretch HD 24.";

    /**
     * @param status the status file's text as the running engine wrote it ("hooked fbeats pid=N", "stock: ..."), null
     *               when there is none (no library for this system, not loaded, or it never reported)
     * @param stretch fatyzzz Stretch (fatyzzz-slice) is loaded: it shows F-Beats in the menu
     * @return the message, or null when there is nothing to say
     */
    public static String pick(String status, boolean stretch) {
        String st = status == null ? "" : status.trim();
        if (st.startsWith("hooked") && st.contains("fbeats")) return stretch ? null : NO_STRETCH;
        if (st.contains("kill switch")) return null; // the user switched it off
        return UNSUPPORTED;
    }

    /** The library has finished deciding ("stock: not hooked" is what it writes first). */
    public static boolean settled(String status) {
        return status != null && !status.trim().startsWith("stock: not hooked");
    }
}
