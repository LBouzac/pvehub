package com.lbouzac.pvehub

import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Portage de ios/Checks/main.swift : une règle changée d'un côté se recopie de l'autre. */
class LogicTest {
    private val j = J.parse("""{"vmid": 101, "name": "web", "cpu": 0.25, "template": 0, "mem": "1024", "on": true, "tags": ["a", "b"], "n": null, "sub": {"x": 2}}""")

    @Test fun jsonDynamique() {
        assertEquals("101", j["vmid"].str)
        assertEquals(101, j["vmid"].int)
        assertEquals(0.25, j["cpu"].num, 0.0)
        assertFalse(j["template"].bool)
        assertTrue(j["on"].bool)
        assertEquals(1024.0, j["mem"].num, 0.0)
        assertEquals(listOf("a", "b"), j["tags"].strs)
        assertTrue(j["n"].isNil)
        assertTrue(j["absent"].isNil)
        assertEquals("", j["absent"].str)
        assertEquals(2, j["sub"]["x"].int)
        assertEquals(0, J(null).arr.size)
    }

    @Test fun jsonId() {
        assertEquals("101", j.id)
        assertEquals("lxc/101", J(mapOf("id" to "lxc/101", "vmid" to 101)).id)
        assertEquals("local:backup/x", J(mapOf("volid" to "local:backup/x")).id)
        assertEquals("12titre", J.parse("""{"ts":12,"title":"titre"}""").id)
    }

    @Test fun jsonTypesInattendus() {
        assertEquals("", J(null).str)
        assertEquals("", J(JSONObject.NULL).str)
        assertEquals(12.0, J.parse("""{"a":"12"}""")["a"].num, 0.0)
        assertTrue(J.parse("[1]")["x"].isNil)
        assertEquals("1", J.parse("""{"n":1.0}""")["n"].str)
        assertEquals("0.0001", J.parse("""{"n":0.0001}""")["n"].str)
        assertEquals("12345678901", J.parse("""{"n":12345678901}""")["n"].str)
        assertEquals("1", j["on"].str)
        // du texte, un objet ou une liste là où on attend un nombre : 0 ou null, jamais d'exception
        for (x in listOf("abc", "", "12d", "NaN")) {
            assertEquals(x, 0.0, J(x).num, 0.0)
            assertNull(x, J(x).opt)
        }
        assertNull(j["sub"].opt)
        assertNull(J(null).opt)
        assertEquals(0, j["tags"].int)
        assertTrue(j["name"].dict.isEmpty() && j["name"].arr.isEmpty())
        assertEquals(mapOf("x" to 2), j["sub"].dict)
        assertTrue(j.dict.containsKey("n") && j.dict["n"] == null)
        assertFalse(J("0").bool || J("").bool)
        assertTrue(J("oui").bool)
    }

    @Test fun jsonIllisible() {
        for (x in listOf("", "<html>502 Bad Gateway</html>", "{\"a\":")) assertThrows(x, JSONException::class.java) { J.parse(x) }
    }

    @Test fun jsonEnvoye() {
        val o = jsonOf(mapOf("report" to null, "id" to "x", "l" to listOf(1, null, mapOf("a" to true)), "j" to j["sub"], "jn" to J(null)))
        val r = JSONObject(o.toString())
        assertTrue(r.has("report") && r.isNull("report") && r.isNull("jn"))
        assertEquals("x", r.getString("id"))
        assertEquals("""[1,null,{"a":true}]""", r.getJSONArray("l").toString())
        assertEquals(2, r.getJSONObject("j").getInt("x"))
    }

    @Test fun formats() {
        assertEquals("0 o", fb(0.0))
        assertEquals("2 Ko", fb(1536.0))
        assertEquals("2 Ko", fb(2560.0)) // 2,5 arrondi comme sur iPhone
        assertEquals("1,0 Go", fb(1_073_741_824.0))
        assertEquals("2,5 To", fb(2.5 * 1_099_511_627_776))
        assertEquals("1 j 1 h", up(90_061.0))
        assertEquals("1 h 2 min", up(3720.0))
        assertEquals(0.0, pct(5.0, 0.0), 0.0)
        assertEquals(100.0, pct(150.0, 100.0), 0.0)
        assertEquals("43", p0(42.6))
        assertEquals("VM", kind("qemu"))
        assertEquals("CT", kind("lxc"))
        assertEquals("En marche", STATUS["running"])
        assertEquals("http://192.168.1.2:8096", withScheme("192.168.1.2:8096"))
        assertEquals("http://192.168.1.2:8080", withScheme("192.168.1.2:8080"))
        assertEquals("HTTPS://x.ts.net", withScheme("HTTPS://x.ts.net"))
        assertEquals("HTTPS://x", withScheme("HTTPS://x"))
        assertEquals("1 cœur", plural(1, "cœur"))
        assertEquals("4 cœurs", plural(4, "cœur"))
        assertEquals("Été", "été".capitalizedFirst())
        assertEquals("", "".capitalizedFirst())
        assertEquals("iPhone", uaName("PVEHub-iOS (iPhone; iOS 26.1)"))
        assertEquals("Android", uaName("PVEHub-Android (Pixel; Android 16)"))
        assertEquals("Appareil inconnu", uaName("curl/8"))
    }

    @Test fun heures() {
        assertEquals("07:05", hmParts("07:05").let { (h, m) -> hmString(h, m) })
        assertEquals(0 to 0, hmParts(""))
        assertEquals(0 to 0, hmParts("99:99"))
    }

    @Test fun dates() {
        val avant = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
        try {
            val t = 1792044300.0 // 15 octobre 2026, 08:05 à Paris
            assertEquals("15 oct. à 08:05", whenTs(t))
            assertEquals("08:05", hm(t))
            assertEquals("jeudi 15 octobre à 08:05", fullWhen(t))
            assertEquals("Jeudi 15 octobre", dayLabel(t))
            val midi = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault())
            assertEquals("Aujourd'hui", dayLabel(midi.toEpochSecond().toDouble()))
            assertEquals("Hier", dayLabel(midi.minusDays(1).toEpochSecond().toDouble()))
        } finally {
            TimeZone.setDefault(avant)
        }
        val now = System.currentTimeMillis() / 1000.0
        assertEquals("il y a 1 min", ago(now))
        assertEquals("il y a 2 h", ago(now - 7300))
        assertEquals("il y a 3 j", ago(now - 3 * 86400 - 60))
    }

    @Test fun cron() {
        assertEquals("Au démarrage", cronFr("@reboot"))
        assertEquals("Chaque minute", cronFr("* * * * *"))
        assertEquals("Toutes les 5 minutes", cronFr("*/5 * * * *"))
        assertEquals("Toutes les heures à :00", cronFr("0 * * * *"))
        assertEquals("Toutes les 2 heures à :30", cronFr("30 */2 * * *"))
        assertEquals("Tous les jours à 03:00", cronFr("0 3 * * *"))
        assertEquals("Du lundi au vendredi à 04:15", cronFr("15 4 * * 1-5"))
        assertEquals("Le lundi, mercredi et vendredi à 03:00", cronFr("0 3 * * mon,wed,fri"))
        assertEquals("Le dimanche à 03:00", cronFr("0 3 * * 7"))
        assertEquals("Le 1er de chaque mois à 03:00", cronFr("0 3 1 * *"))
        assertEquals("Le 15 de chaque mois à 03:00", cronFr("0 3 15 * *"))
        assertNull(cronFr("0 3 * 1 *"))
        assertNull(cronFr("0 3 * * *  extra"))
        assertNull(cronFr("0 3 * * 9"))
    }

    @Test fun planificationProxmox() {
        assertEquals("Tous les jours à 01:00", scheduleFr("01:00"))
        assertEquals("Tous les jours à 01:30", scheduleFr("1:30"))
        assertEquals("Le dimanche à 02:00", scheduleFr("sun 02:00"))
        assertEquals("Du lundi au vendredi à 21:00", scheduleFr("mon..fri 21:00"))
        assertEquals("Le samedi et dimanche à 03:00", scheduleFr("sat,sun 03:00"))
        assertEquals("Planification inconnue", scheduleFr(""))
        assertEquals("*/2:00", scheduleFr("*/2:00"))
        assertEquals("02:00" to "all", bkParse("02:00"))
        assertEquals("21:00" to "week", bkParse("mon..fri 21:00"))
        assertEquals("03:05" to "weekend", bkParse("sat,sun 3:05"))
        assertEquals("02:00" to "sun", bkParse("sun 02:00"))
        assertNull(bkParse("tue 02:00"))
        assertNull(bkParse(""))
        assertEquals("Toutes les machines sauf 101, 102", bkWho(J(mapOf("all" to 1, "exclude" to "101,102"))))
        assertEquals("Machines 101, 102", bkWho(J(mapOf("vmid" to "101,102"))))
    }

    @Test fun messagesHermes() {
        val msg = "Je redémarre :\n```pvehub\n{\"action\":\"reboot\",\"vmid\":101}\n```\nPuis :\n```bash\n$ apt update\n```\n```choix\n- Oui\n- Non\n```"
        assertEquals(listOf("{\"action\":\"reboot\",\"vmid\":101}"), matches(ACTION_RE, msg))
        val parts = splitMessage(msg)
        assertEquals(listOf(null, "pvehub", null, "bash", "choix"), parts.map { it.first })
        assertEquals("$ apt update\n", parts[3].second)
        assertEquals("pvehub", splitMessage("```pvehub {\"action\":\"start\"}```").first().first)
        assertEquals(listOf(null, "bash"), splitMessage("Voici :\n```bash\nls").map { it.first })
        assertEquals(1, splitMessage("juste du texte").size)
        val lxc = """printf 'approve %s exec 101 -- apt update\n' "${'$'}(date +%s)" > /root/.lxc-approve"""
        assertEquals(listOf("exec 101 -- apt update"), lxcGrants("Lance : $lxc et encore $lxc"))
    }
}
