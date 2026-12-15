package com.victor.dspwake.internal;

/**
 * Taking and giving back the assistant role (shell side). Android only lets the current voice
 * interaction service register keyphrase models and load them on the DSP, so backends that need
 * it hold the role while listening and give the user's previous assistant back afterwards.
 */
public final class Assistant {
    private Assistant() {}

    public static String home(String pkg) { return "/data/local/tmp/dspwake/" + pkg; }
    public static String prevFile(String pkg) { return home(pkg) + "/prev-assistant"; }

    public static boolean isHolder(String pkg) {
        if (pkg.isEmpty()) return false;
        return ShellService.exec("cmd role get-role-holders --user 0 android.app.role.ASSISTANT").contains(pkg)
                || ShellService.exec("settings get secure voice_interaction_service").contains(pkg + "/");
    }

    /** Remembers the current assistant, unless it is already us. */
    static void savePrevious(String pkg) {
        String role = ShellService.exec("cmd role get-role-holders --user 0 android.app.role.ASSISTANT").trim();
        if (role.contains(pkg)) return;
        ShellService.exec("mkdir -p " + home(pkg) + " && chmod 755 /data/local/tmp/dspwake " + home(pkg)
                + " && echo '" + role.replace("'", "") + "' > " + prevFile(pkg) + " && chmod 644 " + prevFile(pkg));
    }

    /** The saved assistant (package), or "" for none. */
    public static String previous(String pkg, String fileContent) {
        String p = fileContent == null ? "" : fileContent.trim().split("[;\\s]")[0];
        return p.contains(pkg) ? "" : p;
    }

    static void restore(String pkg) {
        String prev = previous(pkg, ShellService.exec("cat " + prevFile(pkg) + " 2>/dev/null"));
        if (prev.isEmpty()) ShellService.exec("cmd role remove-role-holder --user 0 android.app.role.ASSISTANT " + pkg + " 0");
        else ShellService.exec("cmd role add-role-holder --user 0 android.app.role.ASSISTANT " + prev + " 0");
        ShellService.exec("sleep 1.5; settings delete secure voice_interaction_service");
    }
}
