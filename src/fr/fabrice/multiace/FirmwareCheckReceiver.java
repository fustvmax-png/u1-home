package fr.fabrice.multiace;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Réveil périodique de l'alerte firmware (alarme inexacte ~12 h,
 * reprogrammée au boot) : lance une vérification économe en fond.
 * Ne fait rien si les alertes sont désactivées.
 */
public class FirmwareCheckReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        FirmwareUpdateManager.scheduleAlarm(context);
        FirmwareUpdateManager.maybeCheck(context, false, null);
        MaintenanceStore.checkDueNotifications(context);
    }
}
