package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.CompoundButton;
import android.widget.TextView;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Interrupteurs visibles Trancher/Fichiers + envoi avant print/start. */
final class PrintOptions {
    private static final String K_FLOW="print_opt_dynamic_flow";
    private static final String K_LEVEL="print_opt_leveling";
    private static final String K_TIME="print_opt_timelapse";
    static final class Holder { View view; Switch flow; Switch leveling; Switch timelapse; }
    private PrintOptions(){}
    static PrintOptionsLogic.Options load(Context c){
        android.content.SharedPreferences p=c.getSharedPreferences(ServerConfig.PREFS,Context.MODE_PRIVATE);
        return new PrintOptionsLogic.Options(p.getBoolean(K_FLOW,false),p.getBoolean(K_LEVEL,false),p.getBoolean(K_TIME,false));
    }
    static void save(Context c,PrintOptionsLogic.Options o){
        c.getSharedPreferences(ServerConfig.PREFS,Context.MODE_PRIVATE).edit()
          .putBoolean(K_FLOW,o.flow).putBoolean(K_LEVEL,o.leveling).putBoolean(K_TIME,o.timelapse).apply();
    }
    /** Bloc visible directement dans Trancher (au-dessus d'Envoyer)
     * et dans Fichiers (avant lancement) : Fabrice ne les voyait pas
     * dans la seule confirmation (capture v11.7). Chaque toucher
     * mémorise immédiatement, donc les deux écrans et la confirmation
     * relisent toujours le même choix. */
    static Holder inlineView(final Context c){
        final Holder h=new Holder(); PrintOptionsLogic.Options o=load(c);
        LinearLayout box=new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL);
        float d=c.getResources().getDisplayMetrics().density;
        int pad=(int)(14*d);
        box.setPadding(pad,(int)(10*d),pad,(int)(8*d));
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(Color.rgb(23,27,33)); bg.setCornerRadius(14*d);
        bg.setStroke(Math.max(1,(int)d),Color.rgb(16,185,129));
        box.setBackground(bg);
        TextView title=new TextView(c); title.setText(I18n.t("Options avant impression"));
        title.setTextSize(16); title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(242,243,245)); box.addView(title);
        h.flow=sw(c,"Dynamic flow (calibration du débit)",o.flow,true); box.addView(h.flow);
        h.leveling=sw(c,"Nivellement du plateau",o.leveling,true); box.addView(h.leveling);
        h.timelapse=sw(c,"Timelapse de l’imprimante",o.timelapse,true); box.addView(h.timelapse);
        TextView hint=new TextView(c);
        hint.setText(I18n.t("Le dynamic flow et le nivellement ajoutent du temps avant l’impression. Si l’imprimante refuse une option activée, l’impression ne partira pas."));
        hint.setTextSize(12); hint.setTextColor(Color.rgb(160,166,178));
        hint.setPadding(0,(int)(4*d),0,(int)(4*d)); box.addView(hint);
        CompoundButton.OnCheckedChangeListener saveNow=new CompoundButton.OnCheckedChangeListener(){
            @Override public void onCheckedChanged(CompoundButton b,boolean checked){
                save(c,new PrintOptionsLogic.Options(h.flow.isChecked(),h.leveling.isChecked(),h.timelapse.isChecked()));
            }
        };
        h.flow.setOnCheckedChangeListener(saveNow);
        h.leveling.setOnCheckedChangeListener(saveNow);
        h.timelapse.setOnCheckedChangeListener(saveNow);
        h.view=box; return h;
    }
    /** Resynchronise un bloc déjà affiché (retour sur l'onglet). */
    static void refresh(Context c,Holder h){
        if(h==null) return;
        PrintOptionsLogic.Options o=load(c);
        h.flow.setChecked(o.flow); h.leveling.setChecked(o.leveling);
        h.timelapse.setChecked(o.timelapse);
    }
    static Holder dialogView(Context c,String message){
        Holder h=new Holder(); PrintOptionsLogic.Options o=load(c);
        ScrollView scroll=new ScrollView(c);
        LinearLayout box=new LinearLayout(c); box.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(20*c.getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad/2,pad,0);
        TextView text=new TextView(c); text.setText(message); text.setTextSize(15); box.addView(text);
        TextView title=new TextView(c); title.setText(I18n.t("Options avant impression"));
        title.setTextSize(16); title.setPadding(0,pad,0,pad/3); box.addView(title);
        h.flow=sw(c,"Dynamic flow (calibration du débit)",o.flow); box.addView(h.flow);
        h.leveling=sw(c,"Nivellement du plateau",o.leveling); box.addView(h.leveling);
        h.timelapse=sw(c,"Timelapse de l’imprimante",o.timelapse); box.addView(h.timelapse);
        TextView hint=new TextView(c);
        hint.setText(I18n.t("Le dynamic flow et le nivellement ajoutent du temps avant l’impression. Si l’imprimante refuse une option activée, l’impression ne partira pas."));
        hint.setTextSize(12); hint.setTextColor(Color.rgb(160,166,178)); hint.setPadding(0,pad/3,0,pad/2); box.addView(hint);
        scroll.addView(box); h.view=scroll; return h;
    }
    private static Switch sw(Context c,String label,boolean checked){ return sw(c,label,checked,false); }
    private static Switch sw(Context c,String label,boolean checked,boolean onDark){
        Switch s=new Switch(c); s.setText(I18n.t(label)); s.setTextSize(15); if(onDark) s.setTextColor(Color.rgb(242,243,245)); s.setChecked(checked);
        int pad=(int)(8*c.getResources().getDisplayMetrics().density); s.setPadding(0,pad,0,pad); return s;
    }
    static PrintOptionsLogic.Options fromHolder(Context c,Holder h){
        PrintOptionsLogic.Options o=new PrintOptionsLogic.Options(h.flow.isChecked(),h.leveling.isChecked(),h.timelapse.isChecked());
        save(c,o); return o;
    }
    /** Null si OK; message clair si option demandee refusee/non supportee. Bloquant, fil reseau. */
    static String applyBeforePrint(String origin,PrintOptionsLogic.Options o){
        try{
            HttpURLConnection conn=(HttpURLConnection)new URL(AceStateParser.gcodeScriptUrl(origin,PrintOptionsLogic.command(o))).openConnection();
            conn.setConnectTimeout(4000); conn.setReadTimeout(8000); conn.setRequestMethod("POST"); conn.setDoOutput(true);
            conn.setRequestProperty("User-Agent","U1Home-Android/11.8");
            OutputStream out=conn.getOutputStream(); out.write(new byte[0]); out.close();
            int code=conn.getResponseCode(); conn.disconnect();
            if(code>=200&&code<300) return null;
            if(!PrintOptionsLogic.failureBlocks(o)) return null;
            return I18n.t("Option avant impression refusée par l’imprimante (HTTP ")+code+I18n.t(") : impression non lancée. Vérifie le firmware ou désactive l’option.");
        }catch(Exception e){
            if(!PrintOptionsLogic.failureBlocks(o)) return null;
            return I18n.t("Impossible d’activer les options avant impression : impression non lancée.");
        }
    }
}
