package android.util;

import java.util.Objects;

/**
 * A working stand-in for the framework class of the same name, for unit tests only.
 *
 * androidx.exifinterface keeps tag formats in {@code android.util.Pair}. Unit tests run against a
 * stubbed android.jar in which that class has an empty constructor and therefore null fields, so
 * every EXIF write would fail. Test classes come before the stubs on the class path, which lets
 * this class take the place of the stub and makes the real EXIF code testable on the JVM.
 */
public class Pair<F, S> {
    public final F first;
    public final S second;

    public Pair(F first, S second) {
        this.first = first;
        this.second = second;
    }

    public static <A, B> Pair<A, B> create(A a, B b) {
        return new Pair<>(a, b);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Pair && Objects.equals(((Pair<?, ?>) o).first, first) && Objects.equals(((Pair<?, ?>) o).second, second);
    }

    @Override
    public int hashCode() {
        return Objects.hash(first, second);
    }

    @Override
    public String toString() {
        return "Pair{" + first + " " + second + "}";
    }
}
