package io.github.fatyzzz.quantize;

import bml.actions.ActionProvider;
import bml.actions.Actions;
import io.github.fatyzzz.quantize.core.QuantizeCore.Mode;
import io.github.fatyzzz.quantize.core.QuantizeCore.Params;
import java.util.function.UnaryOperator;

/**
 * Shortcut slots and Commander entries only, no right-click menu: Q and Option+Q (stock, hooked) already cover these
 * from the menus. All use the shared settings.
 */
public final class QuantizeActions implements ActionProvider {
    private static final String P = "fatyzzz_quantize_";

    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_quantize", "fatyzzz Quantize");
        add(a, "quantize", "fatyzzz Quantize", "Quantize", "Quantize", p -> p);
        add(a, "starts_only", "fatyzzz Quantize Starts Only", "Quantize Starts Only", "Quantize Starts",
                p -> p.withMode(Mode.STARTS_ONLY));
        add(a, "ends", "fatyzzz Quantize Ends", "Quantize Ends", "Quantize Ends", p -> p.withMode(Mode.ENDS_ONLY));
        add(a, "half", "fatyzzz Quantize 50%", "Quantize 50%", "Quantize 50%", p -> p.withStrength(0.5));
    }

    private static void add(Actions a, String id, String label, String menuLabel, String undo, UnaryOperator<Params> tweak) {
        a.action(P + id, label).menuLabel(menuLabel).category("fatyzzz_quantize").icon("icon_quantize")
                // From a shortcut or the Commander: null, the editor with notes selected.
                .onRun(ctx -> Quantizer.run(ctx.selection(), undo, tweak));
    }
}
