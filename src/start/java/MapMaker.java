import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.swing.JOptionPane;

/**
 * Starts the map maker that is given to other people. An old Java can run this class, so that it can say what is wrong instead of doing nothing.
 */
public final class MapMaker {

    private static final int JAVA = 21;
    private static final long MEMORY = 1800L << 20;
    private static final String AGAIN = "map.maker.again";

    public static void main(String[] args) {
        String version = System.getProperty("java.specification.version");
        int number = Integer.parseInt(version.startsWith("1.") ? version.substring(2) : version.split("[^0-9]")[0]);
        if (number < JAVA) {
            say("This file needs Java " + JAVA + " or newer, and this computer opened it with Java " + number + ".\n\n"
                + "Use the Windows version of the map maker, which has everything in it,\nor get the free Java " + JAVA + " from adoptium.net.");
            return;
        }
        try {
            // An agent talks to this very program, so it cannot start another one
            boolean agent = Arrays.asList(args).contains("--mcp");
            if (!agent && Runtime.getRuntime().maxMemory() < MEMORY && System.getProperty(AGAIN) == null && again(args)) {
                return;
            }
            List<String> all = new ArrayList<String>(Arrays.asList(args));
            all.add("--own");
            Class.forName("org.redrune.maps.MainKt").getMethod("main", String[].class).invoke(null, (Object) all.toArray(new String[0]));
        } catch (Throwable e) {
            Throwable why = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            why.printStackTrace();
            say("The map maker could not start.\n\n" + (why.getMessage() == null ? why.toString() : why.getMessage()));
            System.exit(1);
        }
    }

    /** Java takes a quarter of the memory of the computer, which is not enough on a small one */
    private static boolean again(String[] args) throws Exception {
        File jar = new File(MapMaker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        File java = new File(System.getProperty("java.home"), "bin/" + (File.separatorChar == '\\' ? "javaw.exe" : "java"));
        if (!jar.isFile() || !java.isFile()) {
            return false;
        }
        List<String> command = new ArrayList<String>(Arrays.asList(java.getPath(), "-Xmx2g", "-D" + AGAIN + "=1", "-jar", jar.getPath()));
        command.addAll(Arrays.asList(args));
        new ProcessBuilder(command).start();
        return true;
    }

    private static void say(String words) {
        System.err.println(words);
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, words, "Map maker", JOptionPane.INFORMATION_MESSAGE);
        }
    }
}
