package com.example.piliplus.nativeapp

// Tables from PiliPlus lib/utils/latex_unicode_data.dart at cc14046fe1af.
// Keep the conversion entirely local. No WebView or typesetting service.
internal object ReplyMathSymbols {
    val sym = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
        "zeta" to "ζ", "eta" to "η", "theta" to "θ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ", "pi" to "π",
        "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "ϕ",
        "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω", "Gamma" to "Γ",
        "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
        "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω", "cdot" to "⋅",
        "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓", "ast" to "∗",
        "star" to "⋆", "bullet" to "•", "circ" to "∘", "degree" to "°", "prime" to "′",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "iint" to "∬", "iiint" to "∭",
        "oint" to "∮", "partial" to "∂", "nabla" to "∇", "infty" to "∞", "approx" to "≈",
        "equiv" to "≡", "neq" to "≠", "ne" to "≠", "eq" to "=", "le" to "≤",
        "leq" to "≤", "leeq" to "≤", "ge" to "≥", "geq" to "≥", "ll" to "≪",
        "gg" to "≫", "rightarrow" to "→", "leftarrow" to "←", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
        "implies" to "⇒", "iff" to "⇔", "to" to "→", "mapsto" to "↦", "longrightarrow" to "⟶",
        "longleftarrow" to "⟵", "leftrightarrow" to "↔", "Leftrightarrow" to "⇔", "Longleftrightarrow" to "⟺", "Alpha" to "A",
        "wedge" to "∧", "vee" to "∨", "land" to "∧", "lor" to "∨", "neg" to "¬",
        "lnot" to "¬", "cap" to "∩", "cup" to "∪", "subset" to "⊂", "subseteq" to "⊆",
        "supset" to "⊃", "supseteq" to "⊇", "setminus" to "∖", "oplus" to "⊕", "otimes" to "⊗",
        "emptyset" to "∅", "varnothing" to "∅", "in" to "∈", "ni" to "∋", "notin" to "∉",
        "forall" to "∀", "exists" to "∃", "mid" to "∣", "nmid" to "∤", "perp" to "⊥",
        "parallel" to "∥", "ldots" to "…", "cdots" to "⋯", "dots" to "…", "vdots" to "⋮",
        "ddots" to "⋱", "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
        "ell" to "ℓ", "varepsilon" to "ε", "angle" to "∠", "therefore" to "∴", "because" to "∵",
        "triangle" to "△", "square" to "□", "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊",
        "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉", "|" to "∥", "sin" to "sin",
        "cos" to "cos", "tan" to "tan", "cot" to "cot", "sec" to "sec", "csc" to "csc",
        "log" to "log", "ln" to "ln", "exp" to "exp", "max" to "max", "min" to "min",
        "lim" to "lim", "lg" to "lg", "arctan" to "arctan", "arcsin" to "arcsin", "arccos" to "arccos",
        "gcd" to "gcd", "lcm" to "lcm", "mod" to "mod", "ker" to "ker", "deg" to "deg",
        "dim" to "dim", "bigcup" to "⋃", "bigcap" to "⋂", "bigoplus" to "⨁", "odot" to "⊙",
    )
    val supMap = mapOf(
        "0" to "⁰", "1" to "¹", "2" to "²", "3" to "³", "4" to "⁴",
        "5" to "⁵", "6" to "⁶", "7" to "⁷", "8" to "⁸", "9" to "⁹",
        "+" to "⁺", "-" to "⁻", "=" to "⁼", "a" to "ᵃ", "b" to "ᵇ",
        "c" to "ᶜ", "d" to "ᵈ", "e" to "ᵉ", "f" to "ᶠ", "g" to "ᵍ",
        "h" to "ʰ", "i" to "ⁱ", "j" to "ʲ", "k" to "ᵏ", "l" to "ˡ",
        "m" to "ᵐ", "n" to "ⁿ", "o" to "ᵒ", "p" to "ᵖ", "r" to "ʳ",
        "s" to "ˢ", "t" to "ᵗ", "u" to "ᵘ", "v" to "ᵛ", "w" to "ʷ",
        "x" to "ˣ", "y" to "ʸ", "z" to "ᶻ", "T" to "ᵀ",
    )
    val subMap = mapOf(
        "0" to "₀", "1" to "₁", "2" to "₂", "3" to "₃", "4" to "₄",
        "5" to "₅", "6" to "₆", "7" to "₇", "8" to "₈", "9" to "₉",
        "+" to "₊", "-" to "₋", "=" to "₌", "i" to "ᵢ", "j" to "ⱼ",
        "n" to "ₙ", "k" to "ₖ", "a" to "ₐ", "e" to "ₑ", "t" to "ₜ",
        "x" to "ₓ", "h" to "ₕ", "m" to "ₘ", "l" to "ₗ", "r" to "ᵣ",
        "s" to "ₛ", "u" to "ᵤ", "v" to "ᵥ",
    )
    val voidCmds = mapOf(
        "left" to "", "right" to "", "big" to "", "Big" to "", "bigl" to "",
        "bigr" to "", "Bigl" to "", "Bigr" to "", "bigg" to "", "Bigg" to "",
        "biggl" to "", "biggr" to "", "limits" to "", "quad" to " ", "qquad" to " ",
        "," to " ", ";" to " ", ":" to " ", "!" to "", "nonumber" to "",
        "notag" to "", "displaystyle" to "", "textstyle" to "",
    )
    val accents = mapOf(
        "vec" to "⃗", "overrightarrow" to "⃗", "hat" to "̂", "tilde" to "̃", "bar" to "̄",
        "overline" to "̅", "underline" to "̲", "dot" to "̇",
    )
    val styleCmds = mapOf(
        "mathbb" to "doublestruck", "Bbb" to "doublestruck", "mathcal" to "script", "mathscr" to "script", "mathfrak" to "fraktur",
        "mathbf" to "bold", "boldsymbol" to "bold", "mathit" to "italic", "mathbfit" to "bold-italic", "mathsf" to "sans",
        "mathtt" to "monospace",
    )
    val styles = mapOf(
        "bold" to intArrayOf(0x1D400, 0x1D41A, 0x1D7CE),
        "italic" to intArrayOf(0x1D434, 0x1D44E, 0),
        "bold-italic" to intArrayOf(0x1D468, 0x1D482, 0),
        "script" to intArrayOf(0x1D49C, 0x1D4B6, 0),
        "bold-script" to intArrayOf(0x1D4D0, 0x1D4EA, 0),
        "fraktur" to intArrayOf(0x1D504, 0x1D51E, 0),
        "doublestruck" to intArrayOf(0x1D538, 0x1D552, 0x1D7D8),
        "bold-fraktur" to intArrayOf(0x1D56C, 0x1D586, 0),
        "sans" to intArrayOf(0x1D5A0, 0x1D5BA, 0x1D7E2),
        "sans-bold" to intArrayOf(0x1D5D4, 0x1D5EE, 0x1D7EC),
        "sans-italic" to intArrayOf(0x1D608, 0x1D622, 0),
        "sans-bold-italic" to intArrayOf(0x1D63C, 0x1D656, 0),
        "monospace" to intArrayOf(0x1D670, 0x1D68A, 0x1D7F6),
    )
    val holes = mapOf(
        "italich" to 0x210e,
        "scriptB" to 0x212c,
        "scriptE" to 0x2130,
        "scriptF" to 0x2131,
        "scriptH" to 0x210b,
        "scriptI" to 0x2110,
        "scriptL" to 0x2112,
        "scriptM" to 0x2133,
        "scriptR" to 0x211b,
        "scripte" to 0x212f,
        "scriptg" to 0x210a,
        "scripto" to 0x2134,
        "frakturC" to 0x212d,
        "frakturH" to 0x210c,
        "frakturI" to 0x2111,
        "frakturR" to 0x211c,
        "frakturZ" to 0x2128,
        "doublestruckC" to 0x2102,
        "doublestruckH" to 0x210d,
        "doublestruckN" to 0x2115,
        "doublestruckP" to 0x2119,
        "doublestruckQ" to 0x211a,
        "doublestruckR" to 0x211d,
        "doublestruckZ" to 0x2124,
    )
}
