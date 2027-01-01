package com.lbouzac.pvehub

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import org.json.JSONException
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Alertes : le serveur envoie du Web Push chiffré à un distributeur UnifiedPush (ntfy), qui réveille l'app.
 * Le connecteur génère les clés et déchiffre ; le distributeur ne voit que des messages chiffrés.
 */
object Push {
    var endpoint by Pref("pushEndpoint", "") // dernière adresse enregistrée sur le serveur, vide = non abonné
        private set
    private var asked by Pref("pushAsked", "")
    var error by mutableStateOf<String?>(null)

    private val manager get() = app.getSystemService(NotificationManager::class.java)
    val distributorInstalled get() = UnifiedPush.getDistributors(app).isNotEmpty()
    val allowed get() = manager.areNotificationsEnabled()
    /** Android ne repose plus la question : il faut passer par ses réglages */
    val refused get() = !allowed && asked.isNotEmpty()

    /** Après connexion : la question n'est posée qu'une fois ; ensuite l'adresse est seulement renouvelée */
    fun auto(activity: MainActivity) {
        if (UnifiedPush.getSavedDistributor(app) != null) { if (allowed) Hub.go { register() } }
        else if (asked.isEmpty() && distributorInstalled) enable(activity)
    }

    fun enable(activity: MainActivity) {
        if (allowed || Build.VERSION.SDK_INT < 33) pick(activity) else activity.askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun answered(activity: MainActivity, ok: Boolean) {
        asked = "1"
        if (ok) pick(activity)
    }

    /** Un seul distributeur : pris d'office ; plusieurs : Android demande lequel */
    private fun pick(activity: MainActivity) {
        asked = "1"
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            if (ok) Hub.go { register() } else error = "Aucune app de notifications choisie."
        }
    }

    private suspend fun register() {
        val info = tryGet { API.get("/api/push") } ?: return
        if (!info["available"].bool) return
        error = null
        try { UnifiedPush.register(app, vapid = info["key"].str) } catch (_: UnifiedPush.VapidNotValidException) { error = "Clé de notifications du serveur invalide." }
        delay(6000) // une app jamais ouverte ne reçoit rien d'Android, et donc ne répond pas
        if (endpoint.isEmpty() && error == null && UnifiedPush.getSavedDistributor(app) != null)
            error = "Ton app de notifications ne répond pas : ouvre ntfy une fois, puis reviens ici."
    }

    suspend fun subscribe(e: PushEndpoint) {
        val keys = e.pubKeySet ?: return
        if (!e.url.startsWith("https://")) {
            error = "Ton serveur ntfy est en http : PVE Hub n'envoie qu'en https. Utilise ntfy.sh, ou une adresse https."
            return
        }
        val old = endpoint
        try {
            API.post("/api/push/subscribe", mapOf(
                "subscription" to mapOf("endpoint" to e.url, "keys" to mapOf("p256dh" to keys.pubKey, "auth" to keys.auth)), "name" to Build.MODEL,
            ))
        } catch (x: APIError) { // nouvel essai au prochain lancement
            error = x.message
            return
        }
        endpoint = e.url
        error = null
        if (old.isNotEmpty() && old != e.url) tryGet { API.post("/api/push/unsubscribe", mapOf("endpoint" to old)) }
    }

    fun failed(r: FailedReason) {
        error = when (r) {
            FailedReason.NETWORK -> "Pas de réseau : réessaie dans un moment."
            FailedReason.ACTION_REQUIRED -> "Ouvre ntfy (ou ton app de notifications) : elle attend une action de ta part."
            else -> "L'abonnement a échoué : ouvre ntfy une fois, puis réessaie."
        }
    }

    /** Abonnement supprimé depuis ntfy */
    suspend fun lost() {
        val old = endpoint
        endpoint = ""
        if (old.isNotEmpty()) tryGet { API.post("/api/push/unsubscribe", mapOf("endpoint" to old)) }
    }

    /** L'adresse actuelle ne reçoit plus rien ; à faire aussi en changeant de serveur, l'ancien cesse alors d'alerter */
    fun forget() {
        if (UnifiedPush.getSavedDistributor(app) != null) UnifiedPush.unregister(app)
        asked = ""
        error = null
    }

    /** Déconnexion : plus d'alertes sur ce téléphone */
    suspend fun disable() {
        lost()
        forget()
        manager.cancelAll()
    }

    fun show(m: J) {
        manager.createNotificationChannel(NotificationChannel("alerts", "Alertes", NotificationManager.IMPORTANCE_HIGH))
        val title = m["title"].str
        val body = m["body"].str
        val tag = m["tag"].str.ifEmpty { title } // même étiquette : remplace la précédente
        val open = Intent(app, MainActivity::class.java).putExtra("url", m["url"].str)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        manager.notify(
            tag, 0,
            Notification.Builder(app, "alerts").setSmallIcon(R.drawable.ic_notif).setColor(0xFF007AFF.toInt())
                .setContentTitle(title).setContentText(body).setStyle(Notification.BigTextStyle().bigText(body)).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(app, tag.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .build(),
        )
    }
}

class PushServiceImpl : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) { Hub.go { Push.subscribe(endpoint) } }
    override fun onRegistrationFailed(reason: FailedReason, instance: String) { Hub.go { Push.failed(reason) } }
    override fun onUnregistered(instance: String) { Hub.go { Push.lost() } }
    override fun onMessage(message: PushMessage, instance: String) {
        if (!message.decrypted) return // pas chiffré avec nos clés : ne vient pas de PVE Hub
        try { Push.show(J.parse(String(message.content))) } catch (_: JSONException) {}
    }
}
