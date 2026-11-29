package io.github.fatyzzz.trackpad;

import bitwig.obf.dLl;
import bitwig.obf.dPw;
import bitwig.obf.dty;

/** Wheel handler Bitwig's dispatcher (dqz) latches for a value control while the scroll goes on. */
final class ValueScroll extends dty {
    private final dPw control;

    ValueScroll(dPw control) {
        super(control);
        this.control = control;
    }

    @Override
    public void beI(dLl e) {
        Hooks.wheel(control, e);
    }
}
