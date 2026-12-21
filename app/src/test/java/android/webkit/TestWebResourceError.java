package android.webkit;

/** The platform constructor is package-private, so test fixtures live in this package. */
public final class TestWebResourceError extends WebResourceError {
    private final int code;
    private final String description;

    public TestWebResourceError(int code, String description) {
        this.code = code;
        this.description = description;
    }

    @Override
    public int getErrorCode() {
        return code;
    }

    @Override
    public CharSequence getDescription() {
        return description;
    }
}
