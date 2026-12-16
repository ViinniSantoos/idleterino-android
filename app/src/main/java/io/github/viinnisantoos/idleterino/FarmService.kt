package io.github.viinnisantoos.idleterino

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.net.wifi.WifiManager

/**
 * Enquanto o app está aberto (na tela ou atrás de outro app), este serviço em primeiro plano (com a notificação fixa que o
 * Android exige) mantém o jogo, as ALTs e as lives rodando. Com "tela desligada" ligado, também segura o processador
 * (wake lock) para seguir com a tela apagada. Tirar o app dos recentes = fechar: para tudo.
 */
class FarmService : Service() {
    private var lock: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private fun soltarWifi() { wifi?.let { try { if (it.isHeld) it.release() } catch (_: Exception) {} }; wifi = null }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PARAR) { fecharTudo(); return START_NOT_STICKY }
        val travar = intent?.getBooleanExtra("lock", false) ?: false
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val parar = PendingIntent.getService(this, 1, Intent(this, FarmService::class.java).setAction(PARAR), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, Avisos.CANAL_FARM)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Idleterino farmando")
            .setContentText(if (travar) "Segue farmando com a tela desligada." else "Segue farmando enquanto você usa outros apps.")
            .setContentIntent(abrir)
            .addAction(Notification.Action.Builder(null, "Fechar o Idleterino", parar).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(7, n)
        if (travar && lock == null) {
            lock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "idleterino:farm").apply { setReferenceCounted(false); acquire() }
        } else if (!travar) { lock?.let { if (it.isHeld) it.release() }; lock = null }
        // Vários celulares desligam o Wi-Fi uns minutos depois de apagar a tela (o jogo cai junto): segura o Wi-Fi ligado.
        if (travar && wifi == null) {
            try {
                @Suppress("DEPRECATION")
                wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "idleterino:farm").apply { setReferenceCounted(false); acquire() }
            } catch (_: Exception) {}
        } else if (!travar) soltarWifi()
        ligado = true
        return START_NOT_STICKY
    }

    // A pessoa tirou o app dos recentes: é "fechar o app" — para o jogo, as ALTs e as lives.
    override fun onTaskRemoved(rootIntent: Intent?) { fecharTudo() }

    private fun fecharTudo() {
        // Avisa o PC que o celular fechou (ele volta a farmar a Twitch/Kick na hora).
        try { Elo.avisar(this, false, false, fim = true)?.join(800) } catch (_: Exception) {}
        ligado = false
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        soltarWifi()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun onDestroy() {
        ligado = false
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        soltarWifi()
        super.onDestroy()
    }

    companion object {
        private const val PARAR = "parar"
        @Volatile var ligado = false
        fun ligar(c: Context, telaDesligada: Boolean) { try { c.startForegroundService(Intent(c, FarmService::class.java).putExtra("lock", telaDesligada)) } catch (_: Exception) {} }
        fun desligar(c: Context) { c.stopService(Intent(c, FarmService::class.java)); ligado = false }
    }
}

object Avisos {
    const val CANAL_FARM = "farm"
    const val CANAL_AVISOS = "avisos"
    private var id = 100
    fun criarCanais(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL_FARM, "Modo farm", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CANAL_AVISOS, "Avisos do jogo", NotificationManager.IMPORTANCE_DEFAULT))
    }
    /** [aba]: a aba que abre ao tocar (ex.: "trader"); sem ela, o app abre onde estava. */
    fun mostrar(c: Context, titulo: String, texto: String, aba: String? = null) {
        val i = Intent(c, MainActivity::class.java).apply { if (aba != null) putExtra("aba", aba) }
        val abrir = PendingIntent.getActivity(c, if (aba != null) 7 else 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CANAL_AVISOS).setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(titulo).setContentText(texto).setStyle(Notification.BigTextStyle().bigText(texto))
            .setContentIntent(abrir).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE) // tela bloqueada: sem detalhes
            .setPublicVersion(Notification.Builder(c, CANAL_AVISOS).setSmallIcon(android.R.drawable.star_on).setContentTitle("Idleterino").setContentText("Novidade no jogo").build())
            .build()
        try { c.getSystemService(NotificationManager::class.java).notify(id++, n) } catch (_: SecurityException) {}
    }
}
