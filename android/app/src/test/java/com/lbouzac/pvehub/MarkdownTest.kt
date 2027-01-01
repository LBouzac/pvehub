package com.lbouzac.pvehub

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    private fun show(s: String) = markdown(s).joinToString("|") { x ->
        (if (x.bold) "B" else "") + (if (x.italic) "I" else "") + (if (x.code) "C" else "") + (x.link?.let { "L($it)" } ?: "") + ":" + x.text
    }

    @Test fun inline() {
        assertEquals(":a |B:gras|: et |C:df -h|: fin", show("a **gras** et `df -h` fin"))
        assertEquals("I:un|: |I:deux", show("*un* _deux_"))
        assertEquals("B:tout |BI:deux", show("**tout *deux***"))
        assertEquals(":voir |L(https://a.fr/x):ici", show("voir [ici](https://a.fr/x)"))
    }

    @Test fun lines() {
        assertEquals("B:Titre|:\n• un\n• deux", show("\n## Titre\n- un\n* deux\n"))
    }

    @Test fun untouched() {
        for (s in listOf("avant_maj_2027", "2 * 3 * 4", "**pas fini", "`pas fini", "[x](javascript:alert)", "a\nb")) assertEquals(":$s", show(s))
        assertEquals("C:a_b_ **c**", show("`a_b_ **c**`")) // rien n'est interprété dans du code
        assertEquals("", show(""))
    }
}
