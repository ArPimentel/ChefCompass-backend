package com.templateproject.api.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Design e-mails Chefs' Compass porté du backend Node (emails.js) :
// un seul modèle premium FR/EN/ES, tableaux + styles inline, aucun
// JavaScript, lisible même images bloquées. Texte + HTML toujours.
public final class EmailDesign {

    public record Email(String subject, String text, String html, String lang) {
    }

    private record Item(String subject, String preheader, String eyebrow, String title,
                        String body, String cta, String noteTitle, String note,
                        List<String> steps, String ignore) {
    }

    private record Copy(String tagline, String hello, String fallback, String ignore,
                        String footer, String noReply, String signature, String contact,
                        Map<String, Item> kinds, Map<String, String> deviceLabels) {
    }

    private EmailDesign() {
    }

    public static String normalizeLang(Object lang) {
        String value = String.valueOf(lang == null ? "" : lang).toLowerCase();
        return List.of("fr", "en", "es").contains(value) ? value : "fr";
    }

    public static Map<String, String> newDeviceLabels(String lang) {
        return COPY.get(normalizeLang(lang)).deviceLabels();
    }

    // Équivalent Node buildEmail : modèle éditable Admin si fourni,
    // sinon textes par défaut du type d'e-mail.
    public static Email build(String kind, String langInput, String name, String link,
                              String siteUrl, Map<String, Object> template,
                              Map<String, Object> vars,
                              List<String[]> details, List<String[]> extraLinks) {
        String lang = normalizeLang(langInput);
        Copy copy = COPY.get(lang);
        String site = siteUrl == null || siteUrl.isBlank()
                ? "https://chef-compass.fr" : siteUrl.replaceAll("/$", "");
        String ctaLink = link == null || link.isBlank() ? site : link;
        if (template != null && notBlank(template.get("subject"))
                && notBlank(template.get("body"))) {
            Map<String, Object> values = new LinkedHashMap<>(vars == null ? Map.of() : vars);
            values.putIfAbsent("prenom", cut(name, 60));
            values.putIfAbsent("lien", ctaLink);
            String subject = fill(text(template.get("subject")), values);
            String body = fill(text(template.get("body")), values);
            // Le lien est déjà dans le bouton : on retire les lignes qui le répètent.
            List<String> kept = new ArrayList<>();
            for (String line : body.split("\n")) {
                if (text(values.get("lien")).isBlank()
                        || !line.contains(text(values.get("lien")))) {
                    kept.add(line);
                }
            }
            body = String.join("\n", kept).replaceAll("\n{3,}", "\n\n").trim();
            Item item = copy.kinds().get(kind);
            String eyebrow = firstText(template.get("eyebrow"),
                    item == null ? "Chefs’ Compass" : item.eyebrow());
            String title = firstText(template.get("title"),
                    item == null ? subject : item.title());
            Copy use = "announcement".equals(kind) ? withIgnore(copy, "") : copy;
            return render(lang, use, site, subject,
                    item == null ? subject : item.preheader(), eyebrow, title, "",
                    body, List.of(), details, extraLinks,
                    item == null ? "Chefs’ Compass" : item.cta(), ctaLink,
                    item == null ? "Chefs’ Compass" : item.noteTitle(),
                    item == null ? copy.footer() : item.note());
        }
        Item item = copy.kinds().getOrDefault(kind, copy.kinds().get("verify"));
        Copy use = item.ignore() == null ? copy : withIgnore(copy, item.ignore());
        String hello = copy.hello() + (name == null || name.isBlank()
                ? "," : " " + cut(name, 60) + ",");
        return render(lang, use, site, item.subject(), item.preheader(), item.eyebrow(),
                item.title(), hello, item.body(), item.steps(), details, extraLinks,
                item.cta(), ctaLink, item.noteTitle(), item.note());
    }

    // E-mail admin : français simple, aucun JSON, aucun détail technique.
    public static Email buildAdmin(Map<String, Object> event, String siteUrl) {
        String site = siteUrl == null || siteUrl.isBlank()
                ? "https://chef-compass.fr" : siteUrl.replaceAll("/$", "");
        Copy copy = withIgnore(COPY.get("fr"),
                "Tu reçois cet e-mail parce que tu administres Chefs’ Compass.");
        String type = text(event.get("type"));
        String[] item = switch (type) {
            case "deletion-confirmation" -> new String[]{
                    "Chefs’ Compass — confirmation de suppression requise",
                    "Suppression sécurisée", "Confirme cette suppression",
                    "Une suppression définitive a été demandée : "
                            + cut(firstText(event.get("deletionSummary"),
                                    "élément Chefs’ Compass"), 300)
                            + ". Rien n'a encore été supprimé."
                            + (event.get("deletionReason") == null ? ""
                                    : "\n\nMotif : " + cut(text(event.get("deletionReason")), 500)),
                    "Ouvre le lien sécurisé, saisis le mot de passe du compte administrateur, "
                            + "puis tape exactement SUPPRIMER. Lien valable 1 heure, utilisable une seule fois."};
            case "profile-pending-approval" -> new String[]{
                    "Chefs’ Compass — un nouveau membre attend ta validation",
                    "Nouveau membre", "Un profil à valider",
                    personName(event) + " vient de confirmer son adresse e-mail. "
                            + "Son profil attend ta validation avant d’apparaître dans la communauté.",
                    "Ouvre la page Admin, lis sa description, puis approuve ou refuse son profil."};
            case "profile-photo-pending" -> new String[]{
                    "Chefs’ Compass — une photo de profil à vérifier",
                    "Photo à vérifier", "Une photo de profil attend ton avis",
                    personName(event) + " a ajouté une photo de profil. "
                            + "Elle reste invisible tant que tu ne l’as pas validée.",
                    "Ouvre la page Admin, regarde la photo, puis approuve-la ou refuse-la."};
            case "image-pending" -> new String[]{
                    "Chefs’ Compass — une photo de recette à vérifier",
                    "Recette à vérifier", "Une photo de recette attend ton avis",
                    event.get("recipeName") == null
                            ? "Une recette attend la validation de sa photo avant publication."
                            : "La recette « " + cut(text(event.get("recipeName")), 120) + " »"
                                    + (event.get("ownerName") == null ? ""
                                            : " de " + cut(text(event.get("ownerName")), 80))
                                    + " attend la validation de sa photo avant publication.",
                    "Ouvre la page Admin, vérifie que la photo montre bien un plat, "
                            + "puis approuve-la ou refuse-la."};
            case "content-report" -> new String[]{
                    "Chefs’ Compass — un contenu a été signalé",
                    "Signalement", "Un membre a signalé un contenu",
                    (event.get("reporterName") == null ? "Un membre"
                            : cut(text(event.get("reporterName")), 80))
                            + " a signalé " + ("comment".equals(event.get("contentType"))
                                    ? "un commentaire" : "un message")
                            + ". Il reste visible tant que tu n’as pas décidé.",
                    "Ouvre la page Admin, lis le contenu signalé, puis garde-le ou masque-le."};
            case "translation-report" -> new String[]{
                    "Chefs’ Compass — une traduction a été signalée",
                    "Signalement", "Une traduction semble incorrecte",
                    "La traduction" + (event.get("recipeName") == null ? " d’une recette"
                            : " de la recette « " + cut(text(event.get("recipeName")), 120) + " »")
                            + " a été signalée par un membre.",
                    "Ouvre la page Admin pour vérifier la traduction concernée."};
            case "password-reset-no-email" -> new String[]{
                    "Chefs’ Compass — un membre n’a pas reçu son e-mail",
                    "Aide à un membre", "Un e-mail de mot de passe n’est pas parti",
                    personName(event) + " a demandé un nouveau mot de passe, "
                            + "mais l’e-mail n’a pas pu être envoyé.",
                    "Vérifie l’envoi des e-mails, puis préviens le membre qu’il peut réessayer."};
            default -> new String[]{
                    "Chefs’ Compass — quelque chose attend ton attention",
                    "À vérifier", "Une action t’attend sur Chefs’ Compass",
                    "Un élément de la communauté attend ta vérification.",
                    "Ouvre la page Admin pour voir ce qui t’attend."};
        };
        List<String[]> details = new ArrayList<>();
        String name = cut((text(event.get("firstName")) + " "
                + text(event.get("lastName"))).trim(), 100);
        if (name.isBlank()) {
            name = cut(text(event.get("ownerName")), 100);
        }
        if (!name.isBlank()) {
            details.add(new String[]{"Membre", name});
        }
        if (event.get("email") != null) {
            details.add(new String[]{"E-mail", cut(text(event.get("email")), 160)});
        }
        if (event.get("recipeName") != null) {
            details.add(new String[]{"Recette", cut(text(event.get("recipeName")), 160)});
        }
        if (event.get("reporterName") != null && "content-report".equals(type)) {
            details.add(new String[]{"Signalé par", cut(text(event.get("reporterName")), 100)});
        }
        String date = formatDateFr(event.get("createdAt"));
        if (!date.isBlank()) {
            details.add(new String[]{"Date", date});
        }
        boolean hasLink = event.get("link") != null
                && !text(event.get("link")).isBlank();
        return render("fr", copy, site, item[0], item[4], item[1], item[2],
                "Bonjour Arturo,", item[3], List.of(), details, List.of(),
                hasLink ? "Confirmer la suppression" : "Ouvrir la page Admin",
                hasLink ? text(event.get("link")) : site + "/admin?lang=fr",
                "Ce qu’il faut faire", item[4]);
    }

    private static Email render(String lang, Copy copy, String site, String subject,
                                String preheader, String eyebrow, String title,
                                String hello, String body, List<String> steps,
                                List<String[]> details, List<String[]> extraLinks,
                                String cta, String ctaLink, String noteTitle, String note) {
        List<String[]> safeDetails = details == null ? List.of() : details;
        List<String[]> safeExtra = extraLinks == null ? List.of() : extraLinks;
        StringBuilder textBody = new StringBuilder(body == null ? "" : body);
        for (String[] detail : safeDetails) {
            textBody.append("\n").append(detail[0]).append(" : ").append(detail[1]);
        }
        if (steps != null && !steps.isEmpty()) {
            textBody.append("\n");
            for (int i = 0; i < steps.size(); i++) {
                textBody.append("\n").append(i + 1).append(". ").append(steps.get(i));
            }
        }
        List<String> parts = new ArrayList<>();
        if (hello != null && !hello.isBlank()) {
            parts.add(hello);
        }
        parts.add(title);
        parts.add(textBody.toString());
        parts.add(cta + " :\n" + ctaLink);
        for (String[] extra : safeExtra) {
            parts.add(extra[0] + " :\n" + extra[1]);
        }
        parts.add(noteTitle + ". " + note);
        if (!copy.ignore().isBlank()) {
            parts.add(copy.ignore());
        }
        parts.add(copy.signature() + "\n" + copy.contact()
                + " contact@chef-compass.fr\n" + site);
        parts.add(copy.footer());
        String text = String.join("\n\n", parts);

        StringBuilder stepsHtml = new StringBuilder();
        if (steps != null && !steps.isEmpty()) {
            stepsHtml.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" "
                    + "cellspacing=\"0\" style=\"margin:24px 0 4px;border-collapse:separate;"
                    + "border-spacing:0 8px;\">");
            for (int i = 0; i < steps.size(); i++) {
                stepsHtml.append("<tr><td width=\"38\" valign=\"top\">"
                        + "<span style=\"display:inline-block;width:30px;height:30px;"
                        + "line-height:30px;border-radius:50%;background:#fff1e5;color:#c2410c;"
                        + "font-size:15px;font-weight:800;text-align:center;\">")
                        .append(i + 1).append("</span></td>"
                        + "<td valign=\"middle\" style=\"font-size:16px;line-height:1.45;"
                        + "color:#4a3426;\">").append(escape(steps.get(i)))
                        .append("</td></tr>");
            }
            stepsHtml.append("</table>");
        }
        StringBuilder detailsHtml = new StringBuilder();
        if (!safeDetails.isEmpty()) {
            detailsHtml.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" "
                    + "cellspacing=\"0\" style=\"margin:22px 0 2px;background:#fff7ed;"
                    + "border:1px solid #fed7aa;border-radius:18px;\">");
            for (String[] detail : safeDetails) {
                detailsHtml.append("<tr><td style=\"padding:11px 18px;font-size:13px;"
                        + "font-weight:800;letter-spacing:.6px;text-transform:uppercase;"
                        + "color:#9a3412;white-space:nowrap;\" valign=\"top\">")
                        .append(escape(detail[0]))
                        .append("</td><td style=\"padding:11px 18px 11px 0;font-size:16px;"
                        + "line-height:1.45;color:#4a3426;word-break:break-word;\">")
                        .append(escape(detail[1])).append("</td></tr>");
            }
            detailsHtml.append("</table>");
        }
        StringBuilder extraHtml = new StringBuilder();
        if (!safeExtra.isEmpty()) {
            extraHtml.append("<p style=\"margin:0 0 20px;text-align:center;font-size:15px;"
                    + "line-height:1.9;\">");
            for (int i = 0; i < safeExtra.size(); i++) {
                if (i > 0) {
                    extraHtml.append("<br>");
                }
                extraHtml.append("<a href=\"").append(escape(safeExtra.get(i)[1]))
                        .append("\" style=\"color:#c2410c;font-weight:800;"
                                + "text-decoration:underline;\">")
                        .append(escape(safeExtra.get(i)[0])).append("</a>");
            }
            extraHtml.append("</p>");
        }
        String html = "<!doctype html>\n<html lang=\"" + lang + "\">\n"
                + "<head><meta charset=\"utf-8\"><meta name=\"viewport\" "
                + "content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light\"><title>"
                + escape(subject) + "</title></head>\n"
                + "<body style=\"margin:0;padding:0;background:#f3e7da;"
                + "font-family:Arial,Helvetica,sans-serif;color:#33261d;\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;"
                + "color:transparent;\">" + escape(preheader) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"background:#f3e7da;padding:28px 12px;\"><tr><td align=\"center\">"
                + "<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"width:100%;max-width:600px;background:#fffaf4;border-radius:28px;"
                + "overflow:hidden;box-shadow:0 18px 48px rgba(74,44,20,.18);\">"
                + "<tr><td style=\"background:#241812;background:linear-gradient(135deg,"
                + "#241812 0%,#4a2412 58%,#9a3412 100%);padding:34px 36px 30px;"
                + "text-align:center;\">"
                + "<a href=\"" + escape(site) + "\" style=\"text-decoration:none;\">"
                + "<img src=\"" + escape(site) + "/assets/icon-512.png\" width=\"76\" "
                + "height=\"76\" alt=\"Chefs’ Compass\" style=\"display:block;margin:0 auto;"
                + "width:76px;height:76px;border:0;border-radius:20px;background:#fff7ed;\"></a>"
                + "<div style=\"margin-top:10px;font-size:32px;line-height:1.1;font-weight:900;"
                + "letter-spacing:-.5px;color:#fff7ed;\">Chefs’ "
                + "<span style=\"color:#fb923c;\">Compass</span></div>"
                + "<div style=\"margin-top:8px;font-size:15px;line-height:1.45;color:#fed7aa;\">"
                + escape(copy.tagline()) + "</div></td></tr>"
                + "<tr><td style=\"padding:36px 38px 14px;\">"
                + "<div style=\"display:inline-block;padding:7px 12px;border-radius:999px;"
                + "background:#fff1e5;color:#c2410c;font-size:12px;font-weight:800;"
                + "letter-spacing:1.2px;text-transform:uppercase;\">" + escape(eyebrow)
                + "</div>"
                + "<h1 style=\"margin:18px 0 14px;font-size:32px;line-height:1.16;"
                + "color:#2b1b12;\">" + escape(title) + "</h1>"
                + (hello == null || hello.isBlank() ? ""
                        : "<p style=\"margin:0 0 12px;font-size:17px;line-height:1.55;"
                                + "color:#4a3426;\"><strong>" + escape(hello)
                                + "</strong></p>")
                + "<p style=\"margin:0;font-size:17px;line-height:1.65;color:#5b4232;\">"
                + escape(body).replace("\n", "<br>") + "</p>"
                + detailsHtml + stepsHtml
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"margin:30px 0 22px;\"><tr><td align=\"center\">"
                + "<a href=\"" + escape(ctaLink) + "\" style=\"display:inline-block;"
                + "max-width:100%;padding:16px 30px;border-radius:999px;background:#ea580c;"
                + "background:linear-gradient(135deg,#f97316,#c2410c);color:#ffffff;"
                + "font-size:17px;font-weight:800;line-height:1.2;text-decoration:none;"
                + "box-shadow:0 10px 24px rgba(194,65,12,.28);\">" + escape(cta)
                + " &nbsp;→</a></td></tr></table>"
                + extraHtml
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"background:#fff4e8;border:1px solid #fed7aa;border-radius:18px;\">"
                + "<tr><td style=\"padding:17px 19px;\">"
                + "<div style=\"font-size:15px;font-weight:800;color:#9a3412;\">"
                + escape(noteTitle) + "</div>"
                + "<div style=\"margin-top:5px;font-size:15px;line-height:1.55;color:#6b4a35;\">"
                + escape(note) + "</div></td></tr></table>"
                + "<p style=\"margin:24px 0 7px;font-size:13px;line-height:1.55;color:#8a6a55;\">"
                + escape(copy.fallback()) + "</p>"
                + "<p style=\"margin:0;word-break:break-all;font-size:13px;line-height:1.55;\">"
                + "<a href=\"" + escape(ctaLink) + "\" style=\"color:#c2410c;"
                + "text-decoration:underline;\">" + escape(ctaLink) + "</a></p>"
                + (copy.ignore().isBlank() ? ""
                        : "<p style=\"margin:22px 0 0;font-size:14px;line-height:1.55;"
                                + "color:#8a6a55;\">" + escape(copy.ignore()) + "</p>")
                + "</td></tr>"
                + "<tr><td style=\"padding:24px 38px 32px;text-align:center;"
                + "border-top:1px solid #f1dfcf;\">"
                + "<div style=\"font-size:16px;font-weight:800;color:#4a3426;\">"
                + escape(copy.signature()) + "</div>"
                + "<div style=\"margin-top:7px;font-size:14px;line-height:1.55;color:#6b4a35;\">"
                + escape(copy.contact())
                + " <a href=\"mailto:contact@chef-compass.fr\" style=\"color:#c2410c;"
                + "font-weight:700;text-decoration:none;\">contact@chef-compass.fr</a></div>"
                + "<div style=\"margin-top:10px;font-size:14px;font-weight:700;color:#6b4a35;\">"
                + escape(copy.footer()) + "</div>"
                + "<div style=\"margin-top:6px;font-size:12px;line-height:1.5;color:#a1836d;\">"
                + escape(copy.noReply()) + "</div>"
                + "<div style=\"margin-top:12px;font-size:13px;\"><a href=\"" + escape(site)
                + "\" style=\"color:#c2410c;font-weight:700;text-decoration:none;\">"
                + "chef-compass.fr</a></div>"
                + "</td></tr></table></td></tr></table></body></html>";
        return new Email(subject, text, html, lang);
    }

    private static Copy withIgnore(Copy copy, String ignore) {
        return new Copy(copy.tagline(), copy.hello(), copy.fallback(), ignore,
                copy.footer(), copy.noReply(), copy.signature(), copy.contact(),
                copy.kinds(), copy.deviceLabels());
    }

    private static String fill(String template, Map<String, Object> vars) {
        String out = template == null ? "" : template;
        for (String key : List.of("prenom", "lien", "annonce", "motif", "date_fin", "duree")) {
            out = out.replaceAll("\\{\\{\\s*" + key + "\\s*\\}\\}",
                    java.util.regex.Matcher.quoteReplacement(text(vars.get(key))));
        }
        return out;
    }

    private static String personName(Map<String, Object> event) {
        String name = cut((text(event.get("firstName")) + " "
                + text(event.get("lastName"))).trim(), 100);
        if (name.isBlank()) {
            name = cut(firstText(event.get("ownerName"), event.get("reporterName")), 100);
        }
        return name.isBlank() ? "Un nouveau membre" : name;
    }

    private static String formatDateFr(Object value) {
        try {
            Instant instant = value == null ? Instant.now() : Instant.parse(text(value));
            return DateTimeFormatter.ofPattern("d MMMM yyyy 'à' HH:mm",
                            Locale.forLanguageTag("fr-FR"))
                    .withZone(ZoneId.of("Europe/Paris")).format(instant);
        } catch (Exception e) {
            return "";
        }
    }

    static String escape(Object value) {
        return text(value).replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static boolean notBlank(Object value) {
        return value != null && !text(value).isBlank();
    }

    private static String firstText(Object first, Object second) {
        return notBlank(first) ? text(first) : text(second);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String cut(String value, int max) {
        String clean = value == null ? "" : value.trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private static Item item(String subject, String preheader, String eyebrow, String title,
                             String body, String cta, String noteTitle, String note,
                             List<String> steps) {
        return new Item(subject, preheader, eyebrow, title, body, cta, noteTitle, note,
                steps, null);
    }

    private static final Map<String, Copy> COPY = buildCopy();

    private static Map<String, Copy> buildCopy() {
        Map<String, Copy> all = new LinkedHashMap<>();

        Map<String, Item> fr = new LinkedHashMap<>();
        fr.put("verify", item("Bienvenue sur Chefs’ Compass — confirme ton e-mail",
                "Plus qu’un clic pour activer ton compte Chefs’ Compass.",
                "Bienvenue dans la communauté", "Ton voyage culinaire commence ici",
                "Ton compte Chefs’ Compass est créé. Confirme ton adresse e-mail pour sécuriser ton compte, compléter ton profil et partager tes recettes avec la communauté.",
                "Confirmer mon e-mail", "Lien valable 24 heures",
                "Pour ta sécurité, ce lien est personnel et ne peut être utilisé qu’une seule fois.",
                List.of("Confirme ton adresse e-mail", "Complète ton profil et ta description",
                        "Découvre les recettes et partage les tiennes")));
        fr.put("welcome", item("Bienvenue sur Chefs’ Compass — ton e-mail est confirmé",
                "Ton compte est actif : à toi les recettes du monde.",
                "Compte confirmé", "Bienvenue chez Chefs’ Compass",
                "Ton adresse e-mail est confirmée et ta session est ouverte. Complète ton profil, enregistre tes recettes préférées et rejoins la communauté.",
                "Compléter mon profil", "Prochaine étape",
                "Ajoute une photo et une courte description à ton profil pour apparaître dans la communauté après validation.",
                List.of("Complète ton profil", "Choisis tes recettes favorites",
                        "Partage ton premier plat")));
        fr.put("reset", item("Chefs’ Compass — réinitialise ton mot de passe",
                "Choisis un nouveau mot de passe en toute sécurité.",
                "Sécurité du compte", "Un nouveau mot de passe ?",
                "Tu as demandé à réinitialiser ton mot de passe Chefs’ Compass. Clique sur le bouton ci-dessous pour en choisir un nouveau.",
                "Réinitialiser mon mot de passe", "Lien valable 1 heure",
                "Ce lien est personnel et à usage unique. Tes sessions ouvertes seront fermées après le changement.",
                List.of()));
        fr.put("passwordChanged", item("Chefs’ Compass — ton mot de passe a été modifié",
                "Confirmation de sécurité de ton compte Chefs’ Compass.",
                "Sécurité du compte", "Mot de passe modifié",
                "Ton mot de passe Chefs’ Compass vient d’être modifié et tes anciennes sessions ont été fermées. Tu peux te reconnecter avec ton nouveau mot de passe.",
                "Me connecter", "Ce n’était pas toi ?",
                "Si tu n’es pas à l’origine de ce changement, réinitialise immédiatement ton mot de passe depuis la page de connexion.",
                List.of()));
        fr.put("newDevice", new Item("Chefs’ Compass — nouvelle connexion à ton compte",
                "Connexion depuis un appareil ou un navigateur inhabituel.",
                "Sécurité du compte", "Nouvelle connexion détectée",
                "Une connexion à ton compte Chefs’ Compass vient d’avoir lieu depuis un appareil ou un navigateur que nous ne reconnaissons pas. Si c’était toi, tu n’as rien à faire. Sinon, sécurise ton compte tout de suite : change ton mot de passe et déconnecte les autres appareils.",
                "Sécuriser mon compte", "Ce n’était pas toi ?",
                "Change ton mot de passe, puis ouvre « Appareils connectés » dans ton profil pour déconnecter les sessions que tu ne reconnais pas.",
                List.of(),
                "Si c’était toi, ignore simplement cet e-mail : nous ne te le renverrons pas pour ce même appareil."));
        fr.put("deleted", item("Chefs’ Compass — ton compte a été supprimé",
                "Confirmation de suppression de ton compte Chefs’ Compass.",
                "Compte supprimé", "Ton compte a été supprimé",
                "Ton compte Chefs’ Compass et tes données personnelles ont été supprimés, comme tu l’as demandé. Merci d’avoir fait partie de la communauté.",
                "Revenir sur Chefs’ Compass", "Ce n’était pas toi ?",
                "Si tu n’es pas à l’origine de cette suppression, contacte-nous rapidement. Tu peux aussi recréer un compte quand tu veux.",
                List.of()));
        fr.put("announcement", item("Chefs’ Compass — annonce à la communauté",
                "Une annonce de l’équipe Chefs’ Compass pour la communauté.",
                "Annonce à la communauté", "Un message de Chefs’ Compass", "",
                "Ouvrir Chefs’ Compass", "À très vite dans la communauté",
                "Retrouve les recettes, les membres et les nouveautés sur Chefs’ Compass.",
                List.of()));
        all.put("fr", new Copy("Les saveurs du monde, guidées comme un chef.", "Bonjour",
                "Le bouton ne fonctionne pas ? Copie ce lien dans ton navigateur :",
                "Si tu n’es pas à l’origine de cette demande, ignore simplement cet e-mail.",
                "Chefs’ Compass — recettes, communauté et saveurs du monde.",
                "E-mail automatique envoyé par Chefs’ Compass.",
                "L’équipe Chefs’ Compass", "Une question ? Écris-nous :", fr,
                Map.of("device", "Appareil", "browser", "Navigateur",
                        "location", "Lieu approximatif", "dateTime", "Date et heure",
                        "phone", "Téléphone", "computer", "Ordinateur", "tablet", "Tablette",
                        "changePassword", "Changer mon mot de passe",
                        "revokeSessions", "Voir et déconnecter mes appareils")));

        Map<String, Item> en = new LinkedHashMap<>();
        en.put("verify", item("Welcome to Chefs’ Compass — confirm your email",
                "One click left to activate your Chefs’ Compass account.",
                "Welcome to the community", "Your culinary journey starts here",
                "Your Chefs’ Compass account has been created. Confirm your email address to secure your account, complete your profile and share your recipes with the community.",
                "Confirm my email", "Link valid for 24 hours",
                "For your security, this link is personal and can only be used once.",
                List.of("Confirm your email address", "Complete your profile and description",
                        "Discover recipes and share your own")));
        en.put("welcome", item("Welcome to Chefs’ Compass — your email is confirmed",
                "Your account is active: the world’s recipes await.",
                "Account confirmed", "Welcome to Chefs’ Compass",
                "Your email address is confirmed. You can now sign in, complete your profile, save your favourite recipes and join the community.",
                "Complete my profile", "Next step",
                "Add a photo and a short description to your profile to appear in the community after approval.",
                List.of("Complete your profile", "Choose your favourite recipes",
                        "Share your first dish")));
        en.put("reset", item("Chefs’ Compass — reset your password",
                "Choose a new password securely.",
                "Account security", "Need a new password?",
                "You asked to reset your Chefs’ Compass password. Click the button below to choose a new one.",
                "Reset my password", "Link valid for 1 hour",
                "This link is personal and single-use. Your open sessions will be closed after the change.",
                List.of()));
        en.put("passwordChanged", item("Chefs’ Compass — your password has been changed",
                "Security confirmation for your Chefs’ Compass account.",
                "Account security", "Password changed",
                "Your Chefs’ Compass password has just been changed and your previous sessions have been closed. You can sign in again with your new password.",
                "Sign in", "Wasn’t you?",
                "If you did not make this change, reset your password immediately from the sign-in page.",
                List.of()));
        en.put("newDevice", new Item("Chefs’ Compass — new sign-in to your account",
                "Sign-in from an unusual device or browser.",
                "Account security", "New sign-in detected",
                "Your Chefs’ Compass account was just signed in from a device or browser we do not recognise. If this was you, there is nothing to do. If not, secure your account now: change your password and sign out other devices.",
                "Secure my account", "Wasn’t you?",
                "Change your password, then open “Connected devices” in your profile to sign out any sessions you do not recognise.",
                List.of(),
                "If this was you, simply ignore this email: we will not send it again for this same device."));
        en.put("deleted", item("Chefs’ Compass — your account has been deleted",
                "Confirmation that your Chefs’ Compass account was deleted.",
                "Account deleted", "Your account has been deleted",
                "Your Chefs’ Compass account and personal data have been deleted, as you requested. Thank you for being part of the community.",
                "Return to Chefs’ Compass", "Wasn’t you?",
                "If you did not request this deletion, contact us quickly. You can also create a new account any time.",
                List.of()));
        en.put("announcement", item("Chefs’ Compass — community announcement",
                "An announcement from the Chefs’ Compass team for the community.",
                "Community announcement", "A message from Chefs’ Compass", "",
                "Open Chefs’ Compass", "See you soon in the community",
                "Find recipes, members and what is new on Chefs’ Compass.",
                List.of()));
        all.put("en", new Copy("Flavours of the world, guided like a chef.", "Hello",
                "Button not working? Copy this link into your browser:",
                "If you did not make this request, simply ignore this email.",
                "Chefs’ Compass — recipes, community and flavours of the world.",
                "Automatic email sent by Chefs’ Compass.",
                "The Chefs’ Compass team", "Questions? Write to us:", en,
                Map.of("device", "Device", "browser", "Browser",
                        "location", "Approximate location", "dateTime", "Date and time",
                        "phone", "Phone", "computer", "Computer", "tablet", "Tablet",
                        "changePassword", "Change my password",
                        "revokeSessions", "View and sign out my devices")));

        Map<String, Item> es = new LinkedHashMap<>();
        es.put("verify", item("Bienvenido a Chefs’ Compass — confirma tu correo",
                "Solo falta un clic para activar tu cuenta de Chefs’ Compass.",
                "Bienvenido a la comunidad", "Tu viaje culinario empieza aquí",
                "Tu cuenta de Chefs’ Compass está creada. Confirma tu correo para proteger tu cuenta, completar tu perfil y compartir tus recetas con la comunidad.",
                "Confirmar mi correo", "Enlace válido durante 24 horas",
                "Por tu seguridad, este enlace es personal y solo puede utilizarse una vez.",
                List.of("Confirma tu correo", "Completa tu perfil y tu descripción",
                        "Descubre recetas y comparte las tuyas")));
        es.put("welcome", item("Bienvenido a Chefs’ Compass — tu correo está confirmado",
                "Tu cuenta está activa: te esperan las recetas del mundo.",
                "Cuenta confirmada", "Bienvenido a Chefs’ Compass",
                "Tu correo está confirmado. Ya puedes iniciar sesión, completar tu perfil, guardar tus recetas favoritas y unirte a la comunidad.",
                "Completar mi perfil", "Siguiente paso",
                "Añade una foto y una descripción breve a tu perfil para aparecer en la comunidad tras la validación.",
                List.of("Completa tu perfil", "Elige tus recetas favoritas",
                        "Comparte tu primer plato")));
        es.put("reset", item("Chefs’ Compass — restablece tu contraseña",
                "Elige una nueva contraseña con seguridad.",
                "Seguridad de la cuenta", "¿Una contraseña nueva?",
                "Pediste restablecer tu contraseña de Chefs’ Compass. Pulsa el botón siguiente para elegir una nueva.",
                "Restablecer mi contraseña", "Enlace válido durante 1 hora",
                "Este enlace es personal y de un solo uso. Tus sesiones abiertas se cerrarán después del cambio.",
                List.of()));
        es.put("passwordChanged", item("Chefs’ Compass — tu contraseña ha sido modificada",
                "Confirmación de seguridad de tu cuenta de Chefs’ Compass.",
                "Seguridad de la cuenta", "Contraseña modificada",
                "Tu contraseña de Chefs’ Compass acaba de modificarse y tus sesiones anteriores se han cerrado. Puedes volver a iniciar sesión con tu nueva contraseña.",
                "Iniciar sesión", "¿No fuiste tú?",
                "Si no hiciste este cambio, restablece tu contraseña inmediatamente desde la página de inicio de sesión.",
                List.of()));
        es.put("newDevice", new Item("Chefs’ Compass — nuevo inicio de sesión en tu cuenta",
                "Inicio de sesión desde un dispositivo o navegador inusual.",
                "Seguridad de la cuenta", "Nuevo inicio de sesión detectado",
                "Se acaba de iniciar sesión en tu cuenta de Chefs’ Compass desde un dispositivo o navegador que no reconocemos. Si fuiste tú, no tienes que hacer nada. Si no, protege tu cuenta ahora: cambia tu contraseña y cierra la sesión en los demás dispositivos.",
                "Proteger mi cuenta", "¿No fuiste tú?",
                "Cambia tu contraseña y luego abre «Dispositivos conectados» en tu perfil para cerrar las sesiones que no reconozcas.",
                List.of(),
                "Si fuiste tú, simplemente ignora este correo: no te lo volveremos a enviar para este mismo dispositivo."));
        es.put("deleted", item("Chefs’ Compass — tu cuenta ha sido eliminada",
                "Confirmación de eliminación de tu cuenta de Chefs’ Compass.",
                "Cuenta eliminada", "Tu cuenta ha sido eliminada",
                "Tu cuenta de Chefs’ Compass y tus datos personales han sido eliminados, como pediste. Gracias por haber formado parte de la comunidad.",
                "Volver a Chefs’ Compass", "¿No fuiste tú?",
                "Si no pediste esta eliminación, escríbenos pronto. También puedes crear una cuenta nueva cuando quieras.",
                List.of()));
        es.put("announcement", item("Chefs’ Compass — anuncio a la comunidad",
                "Un anuncio del equipo de Chefs’ Compass para la comunidad.",
                "Anuncio a la comunidad", "Un mensaje de Chefs’ Compass", "",
                "Abrir Chefs’ Compass", "Hasta pronto en la comunidad",
                "Encuentra recetas, miembros y novedades en Chefs’ Compass.",
                List.of()));
        all.put("es", new Copy("Los sabores del mundo, guiados como un chef.", "Hola",
                "¿El botón no funciona? Copia este enlace en tu navegador:",
                "Si no hiciste esta solicitud, simplemente ignora este correo.",
                "Chefs’ Compass — recetas, comunidad y sabores del mundo.",
                "Correo automático enviado por Chefs’ Compass.",
                "El equipo de Chefs’ Compass", "¿Preguntas? Escríbenos:", es,
                Map.of("device", "Dispositivo", "browser", "Navegador",
                        "location", "Ubicación aproximada", "dateTime", "Fecha y hora",
                        "phone", "Teléfono", "computer", "Ordenador", "tablet", "Tableta",
                        "changePassword", "Cambiar mi contraseña",
                        "revokeSessions", "Ver y cerrar sesión en mis dispositivos")));
        return all;
    }
}
