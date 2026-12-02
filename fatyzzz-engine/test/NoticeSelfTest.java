import io.github.fatyzzz.engine.Notice;

public final class NoticeSelfTest {
    static void eq(Object a, Object b, String what) {
        if (a == null ? b != null : !a.equals(b)) throw new AssertionError(what + ": " + a + " != " + b);
    }

    public static void main(String[] args) {
        eq(Notice.pick("hooked fbeats pid=12\n", true), null, "all fine");
        eq(Notice.pick("hooked fbeats pid=12\n", false), Notice.NO_STRETCH, "no Stretch");
        eq(Notice.pick("stock: fbeats checks failed pid=12", true), Notice.UNSUPPORTED, "checks failed");
        eq(Notice.pick("stock: no engine map pid=12", false), Notice.UNSUPPORTED, "no map");
        eq(Notice.pick("stock: no map pid=12", true), Notice.UNSUPPORTED, "no map x64");
        eq(Notice.pick("stock: not hooked pid=12", true), Notice.UNSUPPORTED, "never decided");
        eq(Notice.pick(null, true), Notice.UNSUPPORTED, "no status");
        eq(Notice.pick("stock: kill switch pid=12", true), null, "kill switch");
        eq(Notice.pick("stock: kill switch pid=12", false), null, "kill switch, no Stretch");
        eq(Notice.settled(null), false, "settled null");
        eq(Notice.settled("stock: not hooked pid=1"), false, "settled first");
        eq(Notice.settled("stock: fbeats checks failed pid=1"), true, "settled failed");
        eq(Notice.settled("hooked fbeats pid=1"), true, "settled hooked");
        System.out.println("ENGINE_OK");
    }
}
