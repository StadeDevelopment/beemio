package dev.stade.beemio.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.stade.beemio.BeemSession

class OfferActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val offerId = intent.getLongExtra(EXTRA_OFFER, -1)
        val accept = intent.getBooleanExtra(EXTRA_ACCEPT, false)
        val service = BeemSession.require()
        val current = service.state.value.incomingOffer
        if (current != null && current.id == offerId) service.answerOffer(accept)
        BeemForegroundService.clearIncoming(context)
    }

    companion object {
        const val EXTRA_OFFER = "dev.stade.beemio.extra.OFFER"
        const val EXTRA_ACCEPT = "dev.stade.beemio.extra.ACCEPT"
    }
}
