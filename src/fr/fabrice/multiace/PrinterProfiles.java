package fr.fabrice.multiace;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Profils d'imprimantes multiples (nom + adresse), un profil actif.
 *
 * Stockage : SharedPreferences {@link ServerConfig#PREFS} (« multiace »),
 *   - {@link #PREF_PROFILES} : JSON {"version":1,"profiles":[{id,name,url}]}
 *   - {@link #PREF_ACTIVE_ID} : id du profil actif
 *   - {@link ServerConfig#PREF_URL} (« server_url ») : toujours synchronisé
 *     avec l'URL du profil actif (ou absent s'il n'y en a aucun), pour que
 *     les widgets et le code existants qui lisent l'adresse unique
 *     continuent de suivre l'imprimante active sans modification.
 *
 * Migration : s'il n'y a aucun profil mais que « server_url » existe
 * (installation d'avant les profils), un profil « Snapmaker U1 » est créé
 * avec cette adresse et devient actif. La migration est persistée dès le
 * premier {@link #load(Context)}.
 *
 * Compatibilité ascendante : si du code existant écrit directement
 * « server_url » (ServerConfig.saveServerUrl) avec une adresse différente
 * de celle du profil actif, {@link #load(Context)} l'interprète comme un
 * changement d'adresse : bascule vers le profil portant déjà cette
 * adresse s'il existe, sinon mise à jour de l'URL du profil actif.
 * Le nouvel écran de réglages devrait néanmoins passer par
 * {@link #add}, {@link #update} et {@link #setActive}.
 *
 * Suppression : supprimer le dernier profil est autorisé ; il n'y a alors
 * plus de profil actif et « server_url » est retiré (les widgets affichent
 * leur état « à configurer »). Supprimer le profil actif alors qu'il en
 * reste d'autres active le premier profil restant.
 *
 * La logique pure (sérialisation, migration, réconciliation) est exposée
 * en méthodes statiques sur String/List, testable hors Android
 * (voir tests/PrinterProfilesTest.java).
 */
final class PrinterProfiles {

    static final String PREF_PROFILES = "printer_profiles";
    static final String PREF_ACTIVE_ID = "active_printer_id";

    /** Nom du profil créé par la migration depuis l'adresse unique. */
    static final String MIGRATED_NAME = "Snapmaker U1";

    /** Un profil d'imprimante : identifiant stable, nom affiché, URL normalisée. */
    static final class Profile {
        final String id;
        final String name;
        final String url;

        Profile(String id, String name, String url) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
        }

        Profile withNameUrl(String newName, String newUrl) {
            return new Profile(id, newName, newUrl);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Profile)) {
                return false;
            }
            Profile that = (Profile) other;
            return id.equals(that.id) && name.equals(that.name) && url.equals(that.url);
        }

        @Override
        public int hashCode() {
            return (id.hashCode() * 31 + name.hashCode()) * 31 + url.hashCode();
        }

        @Override
        public String toString() {
            return name + " <" + url + ">";
        }
    }

    /** Résultat pur de la réconciliation profils/actif/adresse héritée. */
    static final class Reconciled {
        final List<Profile> profiles;
        /** Id du profil actif, ou null s'il n'y a aucun profil. */
        final String activeId;
        /** true si l'état réconcilié diffère de l'état stocké lu. */
        final boolean changed;

        Reconciled(List<Profile> profiles, String activeId, boolean changed) {
            this.profiles = profiles;
            this.activeId = activeId;
            this.changed = changed;
        }

        Profile activeProfile() {
            return findById(profiles, activeId);
        }
    }

    private PrinterProfiles() {
    }

    // ------------------------------------------------------------- API prefs

    /**
     * Tous les profils, dans l'ordre d'ajout (jamais null, liste
     * immuable). Déclenche la migration/réconciliation et la persiste
     * si nécessaire, puis resynchronise « server_url » sur l'actif.
     */
    static synchronized List<Profile> load(Context context) {
        return reconcileAndPersist(context).profiles;
    }

    /** Profil actif, ou null si aucun profil n'est configuré. */
    static synchronized Profile active(Context context) {
        return reconcileAndPersist(context).activeProfile();
    }

    /** URL normalisée du profil actif, ou null si aucun profil. */
    static synchronized String activeUrl(Context context) {
        Profile profile = active(context);
        return profile == null ? null : profile.url;
    }

    /**
     * Active le profil d'id donné et synchronise « server_url » dessus.
     * Renvoie false (sans rien changer) si l'id est inconnu.
     */
    static synchronized boolean setActive(Context context, String id) {
        Reconciled state = reconcileAndPersist(context);
        Profile target = findById(state.profiles, id);
        if (target == null) {
            return false;
        }
        persist(context, state.profiles, target.id);
        return true;
    }

    /**
     * Ajoute un profil. L'adresse est normalisée via AddressParser ;
     * renvoie null (sans rien changer) si elle est invalide. Un nom vide
     * est remplacé par l'hôte de l'adresse. Le nouveau profil devient
     * actif s'il n'y en avait aucun ; sinon l'actif ne change pas.
     */
    static synchronized Profile add(Context context, String name, String rawUrl) {
        String url = AddressParser.normalize(rawUrl);
        if (url == null) {
            return null;
        }
        Reconciled state = reconcileAndPersist(context);
        Profile created = new Profile(UUID.randomUUID().toString(),
                cleanName(name, url), url);
        List<Profile> profiles = new ArrayList<>(state.profiles);
        profiles.add(created);
        String activeId = state.activeId == null ? created.id : state.activeId;
        persist(context, profiles, activeId);
        return created;
    }

    /**
     * Renomme / change l'adresse d'un profil existant. Renvoie false
     * (sans rien changer) si l'id est inconnu ou l'adresse invalide.
     * Si c'est le profil actif, « server_url » suit la nouvelle adresse.
     */
    static synchronized boolean update(Context context, String id,
                                       String name, String rawUrl) {
        String url = AddressParser.normalize(rawUrl);
        if (url == null) {
            return false;
        }
        Reconciled state = reconcileAndPersist(context);
        List<Profile> profiles = new ArrayList<>(state.profiles);
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id.equals(id)) {
                profiles.set(i, profiles.get(i).withNameUrl(cleanName(name, url), url));
                persist(context, profiles, state.activeId);
                return true;
            }
        }
        return false;
    }

    /**
     * Supprime un profil. Autorisé même pour le dernier : il n'y a alors
     * plus d'actif et « server_url » est retiré. Si le profil supprimé
     * était actif et qu'il en reste, le premier restant devient actif
     * (et « server_url » suit). Renvoie false si l'id est inconnu.
     */
    static synchronized boolean delete(Context context, String id) {
        Reconciled state = reconcileAndPersist(context);
        List<Profile> profiles = new ArrayList<>(state.profiles);
        boolean removed = false;
        for (int i = 0; i < profiles.size(); i++) {
            if (profiles.get(i).id.equals(id)) {
                profiles.remove(i);
                removed = true;
                break;
            }
        }
        if (!removed) {
            return false;
        }
        String activeId = state.activeId;
        if (activeId != null && activeId.equals(id)) {
            activeId = profiles.isEmpty() ? null : profiles.get(0).id;
        }
        persist(context, profiles, activeId);
        return true;
    }

    // --------------------------------------------------------- Persistance

    private static Reconciled reconcileAndPersist(Context context) {
        SharedPreferences prefs =
                context.getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE);
        String serialized = prefs.getString(PREF_PROFILES, null);
        String storedActiveId = prefs.getString(PREF_ACTIVE_ID, null);
        String legacyUrl = AddressParser.normalize(prefs.getString(ServerConfig.PREF_URL, null));
        Reconciled state = reconcile(serialized, storedActiveId, legacyUrl);
        Profile active = state.activeProfile();
        String expectedLegacy = active == null ? null : active.url;
        if (state.changed || !equalsNullable(expectedLegacy, legacyUrl)) {
            persist(context, state.profiles, state.activeId);
        }
        return state;
    }

    /** Écrit profils + actif + « server_url » synchronisé, en une fois. */
    private static void persist(Context context, List<Profile> profiles, String activeId) {
        SharedPreferences.Editor editor = context
                .getSharedPreferences(ServerConfig.PREFS, Context.MODE_PRIVATE).edit();
        editor.putString(PREF_PROFILES, serialize(profiles));
        Profile active = findById(profiles, activeId);
        if (active == null) {
            editor.remove(PREF_ACTIVE_ID);
            editor.remove(ServerConfig.PREF_URL);
        } else {
            editor.putString(PREF_ACTIVE_ID, active.id);
            editor.putString(ServerConfig.PREF_URL, active.url);
        }
        // Commit synchrone : l'id de profil doit survivre à une
        // mise à jour immédiate (entretien rattaché au profil).
        editor.commit();
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String cleanName(String name, String normalizedUrl) {
        String trimmed = name == null ? "" : name.trim();
        if (!trimmed.isEmpty()) {
            return trimmed;
        }
        String host = AddressParser.displayAddress(normalizedUrl);
        return host == null || host.isEmpty() ? MIGRATED_NAME : host;
    }

    // ---------------------------------------------------------- Logique pure

    /**
     * Réconcilie l'état stocké : migration depuis l'adresse héritée,
     * réparation de l'actif, prise en compte d'une écriture directe de
     * « server_url » par du code existant. Fonction pure.
     *
     * @param serialized     contenu de PREF_PROFILES, ou null si absent
     * @param storedActiveId contenu de PREF_ACTIVE_ID, ou null si absent
     * @param legacyUrl      « server_url » déjà normalisé, ou null
     */
    static Reconciled reconcile(String serialized, String storedActiveId, String legacyUrl) {
        List<Profile> parsed = parseStrict(serialized);
        boolean changed = false;
        List<Profile> profiles;
        if (parsed == null) {
            // Absent ou illisible : repartir de l'adresse héritée si elle
            // existe (migration), sinon aucun profil.
            profiles = new ArrayList<>();
            changed = serialized != null; // JSON corrompu : à réécrire proprement
        } else {
            profiles = new ArrayList<>(parsed);
        }
        // Normaliser les URL stockées, écarter celles devenues invalides.
        for (int i = profiles.size() - 1; i >= 0; i--) {
            String normalized = AddressParser.normalize(profiles.get(i).url);
            if (normalized == null) {
                profiles.remove(i);
                changed = true;
            } else if (!normalized.equals(profiles.get(i).url)) {
                profiles.set(i, profiles.get(i).withNameUrl(profiles.get(i).name, normalized));
                changed = true;
            }
        }

        String activeId = findById(profiles, storedActiveId) == null
                ? null : storedActiveId;

        if (profiles.isEmpty()) {
            if (legacyUrl != null) {
                // Migration : adresse unique d'avant les profils.
                Profile migrated = new Profile(newProfileId(profiles), MIGRATED_NAME, legacyUrl);
                profiles.add(migrated);
                activeId = migrated.id;
                changed = true;
            } else {
                if (storedActiveId != null) {
                    changed = true;
                }
                return new Reconciled(immutable(profiles), null, changed);
            }
        }

        if (activeId == null) {
            activeId = profiles.get(0).id;
            changed = true;
        }

        // Écriture directe de « server_url » par du code existant :
        // adresse différente de l'actif = bascule ou mise à jour.
        Profile active = findById(profiles, activeId);
        if (legacyUrl != null && active != null && !legacyUrl.equals(active.url)) {
            Profile matching = findByUrl(profiles, legacyUrl);
            if (matching != null) {
                activeId = matching.id;
            } else {
                int index = profiles.indexOf(active);
                profiles.set(index, active.withNameUrl(active.name, legacyUrl));
            }
            changed = true;
        }
        if (!equalsNullable(activeId, storedActiveId)) {
            changed = true;
        }
        return new Reconciled(immutable(profiles), activeId, changed);
    }

    /** Id déterministe libre (« profil-1 », « profil-2 », …) pour la migration. */
    private static String newProfileId(List<Profile> existing) {
        for (int n = 1; ; n++) {
            String candidate = "profil-" + n;
            if (findById(existing, candidate) == null) {
                return candidate;
            }
        }
    }

    static Profile findById(List<Profile> profiles, String id) {
        if (profiles == null || id == null) {
            return null;
        }
        for (Profile profile : profiles) {
            if (profile.id.equals(id)) {
                return profile;
            }
        }
        return null;
    }

    static Profile findByUrl(List<Profile> profiles, String url) {
        if (profiles == null || url == null) {
            return null;
        }
        for (Profile profile : profiles) {
            if (profile.url.equals(url)) {
                return profile;
            }
        }
        return null;
    }

    private static List<Profile> immutable(List<Profile> profiles) {
        return Collections.unmodifiableList(new ArrayList<>(profiles));
    }

    // ------------------------------------------------------ (Dé)sérialisation

    /** JSON versionné, échappé proprement (guillemets, retours, unicode). */
    static String serialize(List<Profile> profiles) {
        StringBuilder out = new StringBuilder("{\"version\":1,\"profiles\":[");
        if (profiles != null) {
            for (int i = 0; i < profiles.size(); i++) {
                Profile profile = profiles.get(i);
                if (i > 0) {
                    out.append(',');
                }
                out.append("{\"id\":").append(quote(profile.id))
                        .append(",\"name\":").append(quote(profile.name))
                        .append(",\"url\":").append(quote(profile.url))
                        .append('}');
            }
        }
        return out.append("]}").toString();
    }

    /**
     * Relit un JSON produit par {@link #serialize} (tolère aussi un
     * tableau nu). Entrées sans id/url et ids en double écartés.
     * Renvoie une liste vide si l'entrée est null/vide/illisible.
     */
    static List<Profile> parse(String serialized) {
        List<Profile> parsed = parseStrict(serialized);
        return parsed == null ? Collections.<Profile>emptyList() : parsed;
    }

    /** Comme parse, mais null si absent/illisible (≠ liste vide valide). */
    private static List<Profile> parseStrict(String serialized) {
        if (serialized == null || serialized.trim().isEmpty()) {
            return null;
        }
        try {
            Object root = MiniJson.parse(serialized);
            List<Object> entries = null;
            if (root instanceof List) {
                entries = PrinterStatus.asList(root);
            } else {
                Map<String, Object> map = PrinterStatus.asMap(root);
                if (map != null) {
                    entries = PrinterStatus.asList(map.get("profiles"));
                }
            }
            if (entries == null) {
                return null;
            }
            List<Profile> profiles = new ArrayList<>();
            for (Object entry : entries) {
                Map<String, Object> map = PrinterStatus.asMap(entry);
                if (map == null) {
                    continue;
                }
                String id = PrinterStatus.asString(map.get("id"), "").trim();
                String name = PrinterStatus.asString(map.get("name"), "");
                String url = PrinterStatus.asString(map.get("url"), "").trim();
                if (id.isEmpty() || url.isEmpty() || findById(profiles, id) != null) {
                    continue;
                }
                profiles.add(new Profile(id, name, url));
            }
            return profiles;
        } catch (Exception e) {
            return null;
        }
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        String text = value == null ? "" : value;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.append('"').toString();
    }
}
