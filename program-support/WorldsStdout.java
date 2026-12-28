import mars.ProgramStatement;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

// Sends what the program prints as @stdout_written, with the line of the
// student's instruction that printed it. MARS's print syscalls and syscall 15
// to file descriptor 1 all write to System.out, so one buffer catches them.
// What a world call prints is sent with no line.
class WorldsStdout implements WorldsRun.Step {
    private static final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private static String lastLine = "";

    static void install() {
        if (!WorldsRun.sending()) return;
        System.setOut(new PrintStream(printed, true));
    }

    public void fetched(ProgramStatement statement, int address, boolean inStudentFile) {
        send();
        lastLine = inStudentFile ? "" + statement.getSourceLine() : "";
    }

    static void send() {
        if (printed.size() == 0) return;
        WorldsRun.send("@stdout_written", lastLine, WorldsRun.escape(new String(printed.toByteArray(), StandardCharsets.UTF_8)));
        printed.reset();
    }
}
