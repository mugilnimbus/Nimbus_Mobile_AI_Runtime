package com.nimbus.ai.runtime

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder

/**
 * Lets an app wake the runtime without a screen. Some Android builds (HyperOS, for one) freeze an app in the
 * background, and a network request does not wake it; connecting to a service does. Opening the access screen wakes it
 * too, but closing that screen brings the other app back to the front, which can freeze the runtime again at once.
 *
 * It does nothing else: no data, no calls and no model. The endpoint still asks for a token on every request.
 */
class WakeService : Service() {
    override fun onBind(intent: Intent?): IBinder = Binder()
}
