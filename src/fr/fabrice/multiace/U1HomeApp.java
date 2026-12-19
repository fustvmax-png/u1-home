package fr.fabrice.multiace;

import android.app.Application;

/**
 * Point d'entrée du processus (v10.2) : applique la langue choisie
 * avant tout écran, widget, notification ou service.
 */
public class U1HomeApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        I18n.init(this);
    }
}
