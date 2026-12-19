package fr.fabrice.multiace;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;

/**
 * Déclencheurs d'opportunité des widgets (v7.2) : écran allumé,
 * déverrouillage et retour du réseau. Ces événements ne peuvent
 * pas être déclarés au manifeste (SCREEN_ON / USER_PRESENT sont
 * réservés aux receivers dynamiques) : on les enregistre donc
 * depuis l'application au premier plan et depuis le service de
 * surveillance quand il tourne. L'alarme unique 60 s reste le
 * déclencheur principal quand aucun des deux ne vit ; tous les
 * déclencheurs passent par l'anti-rafale des providers, donc
 * aucun empilement de récupérations.
 */
final class WidgetTriggers {

    static final class Handle {
        private final Context appContext;
        private BroadcastReceiver receiver;
        private ConnectivityManager.NetworkCallback networkCallback;

        private Handle(Context appContext) {
            this.appContext = appContext;
        }

        void close() {
            if (receiver != null) {
                try {
                    appContext.unregisterReceiver(receiver);
                } catch (Throwable ignored) {
                }
                receiver = null;
            }
            if (networkCallback != null) {
                try {
                    ConnectivityManager manager = (ConnectivityManager)
                            appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
                    if (manager != null) {
                        manager.unregisterNetworkCallback(networkCallback);
                    }
                } catch (Throwable ignored) {
                }
                networkCallback = null;
            }
        }
    }

    private WidgetTriggers() {
    }

    static Handle register(Context context) {
        final Context appContext = context.getApplicationContext();
        Handle handle = new Handle(appContext);
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    refreshWidgets(appContext);
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            appContext.registerReceiver(receiver, filter);
            handle.receiver = receiver;
        } catch (Throwable ignored) {
            // L'alarme 60 s reste le déclencheur principal.
        }
        try {
            ConnectivityManager manager = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager != null) {
                ConnectivityManager.NetworkCallback callback =
                        new ConnectivityManager.NetworkCallback() {
                            @Override
                            public void onAvailable(Network network) {
                                refreshWidgets(appContext);
                            }
                        };
                manager.registerDefaultNetworkCallback(callback);
                handle.networkCallback = callback;
            }
        } catch (Throwable ignored) {
            // Idem : jamais bloquant.
        }
        return handle;
    }

    private static void refreshWidgets(Context context) {
        try {
            // Écran allumé / déverrouillage / réseau : relancer le
            // temps réel widget si besoin (v7.3).
            WidgetRealtimeService.startIfNeeded(context);
        } catch (Throwable ignored) {
        }
        try {
            CameraWidgetProvider.requestAutoUpdate(context);
        } catch (Throwable ignored) {
        }
        try {
            PrintWidgetProvider.requestAutoUpdate(context);
        } catch (Throwable ignored) {
        }
    }
}
