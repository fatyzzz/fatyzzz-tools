package io.github.fatyzzz.engine;

import bitwig.obf.Fyy; // grain size: beI small, Gef normal (default), sCA large
import bitwig.obf.Nr3; // an audio event's content: xDy()/Gef(kOT) tail, n1g()/Gef(Fyy) grain size
import bitwig.obf.bVY; // a UI label
import bitwig.obf.dfO;
import bitwig.obf.htt; // dropdown accessor: Gef(obj) get, beI(obj, value) set
import bitwig.obf.kOT; // tail: beI none, Gef grain, sCA ping-pong
import bitwig.obf.poA; // an audio event
import com.bitwig.ramona.core.WG;
import com.bitwig.ramona.core.ytz;

/**
 * "Beats+" as a 4th item of the audio event Inspector's Tail dropdown.
 *
 * <p>Bitwig can't get a 4th tail enum value (saved as an int id, unknown ids fail the project load), so Beats+ is saved
 * as Tail = Ping-pong + Grain size = Large. Grain size is hidden and unused in Slice mode, so without this mod such a
 * clip opens and plays as plain Ping-pong. With the mod the engine record of a marked Slice event carries tail 3,
 * which only our native render handles.
 */
public final class BeatsPlus implements WG {
    static final BeatsPlus ITEM = new BeatsPlus();
    private static final bVY LABEL = bVY.beI("Beats+", false);

    private BeatsPlus() {}

    // Everything but the label is Ping-pong's, so code asking the item for an id or definition gets a real one.
    @Override public bVY ar_() { return LABEL; }
    @Override public String Gef() { return kOT.sCA.Gef(); }
    @Override public int beI() { return kOT.sCA.beI(); }
    @Override public String MgQ() { return kOT.sCA.MgQ(); }
    @Override public int sCA() { return kOT.sCA.sCA(); }
    @Override public dfO BBg() { return kOT.sCA.BBg(); }
    @Override public String toString() { return "Beats+"; }

    static boolean marked(Nr3 c) {
        return c != null && c.xDy() == kOT.sCA && c.n1g() == Fyy.sCA;
    }

    /** Tail dropdown accessor. hlX opens one transaction around all set calls of an edit, so both writes are one undo step. */
    static final class Access implements htt {
        @Override
        public Object Gef(ytz o) {
            Nr3 c = ((poA) o).p1J();
            return marked(c) ? ITEM : c.xDy();
        }

        @Override
        public void beI(ytz o, Object v) {
            Nr3 c = ((poA) o).p1J();
            if (v == ITEM) {
                c.Gef(Fyy.sCA);
                c.Gef(kOT.sCA);
                return;
            }
            if (marked(c)) c.Gef(Fyy.Gef); // leaving Beats+: drop our marker, keep a grain size the user set otherwise
            c.Gef((kOT) v);
        }
    }
}
