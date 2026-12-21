package android.net;

/**
 * A working stand-in for the framework class of the same name, for unit tests only.
 *
 * Unit tests run against a stubbed android.jar in which {@code Uri.parse} returns null, so nothing
 * that holds a Uri could be built. Test classes come before the stubs on the class path, which
 * lets this class take the place of the stub. It keeps the text and nothing else – enough for
 * code that stores, compares and prints URIs, not for code that takes them apart.
 */
public final class Uri {
    private final String text;

    private Uri(String text) {
        this.text = text;
    }

    public static Uri parse(String uriString) {
        return new Uri(uriString);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Uri && ((Uri) o).text.equals(text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return text;
    }
}
