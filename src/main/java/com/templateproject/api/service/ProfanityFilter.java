package com.templateproject.api.service;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

// Filtre langage grossier des commentaires — FR / EN / ES, côté serveur.
// Mots entiers seulement : « culinaire », « con pollo » ou « a bite »
// ne sont jamais bloqués. Variantes gérées : accents, majuscules,
// lettres répétées, leet, ponctuation et lettres séparées.
@Service
public class ProfanityFilter {

    public record Result(boolean blocked, boolean severe) {
    }

    private static final List<String> WORDS = List.of(
            "merde",
            "merdes",
            "putain",
            "pute",
            "putes",
            "salope",
            "salopes",
            "connard",
            "connards",
            "connasse",
            "conne",
            "encule",
            "encules",
            "enculer",
            "nique",
            "niquer",
            "batard",
            "batards",
            "bordel",
            "foutre",
            "abruti",
            "abrutie",
            "cretin",
            "cretine",
            "imbecile",
            "idiot",
            "idiote",
            "debile",
            "gogol",
            "tarlouze",
            "pede",
            "pouffiasse",
            "grognasse",
            "chier",
            "chiant",
            "chiante",
            "emmerde",
            "emmerdeur",
            "couille",
            "couilles",
            "branleur",
            "branleuse",
            "salaud",
            "salauds",
            "ordure",
            "pourriture",
            "raclure",
            "enfoire",
            "enfoires",
            "fuck",
            "fucks",
            "fucked",
            "fucker",
            "fucking",
            "motherfucker",
            "shit",
            "shits",
            "bullshit",
            "bitch",
            "bitches",
            "bastard",
            "bastards",
            "asshole",
            "assholes",
            "dickhead",
            "whore",
            "whores",
            "slut",
            "sluts",
            "cunt",
            "wanker",
            "douchebag",
            "scumbag",
            "moron",
            "dumbass",
            "jackass",
            "mierda",
            "mierdas",
            "puta",
            "putas",
            "puto",
            "putos",
            "joder",
            "jodete",
            "cabron",
            "cabrones",
            "cabrona",
            "gilipollas",
            "idiota",
            "idiotas",
            "imbecil",
            "estupido",
            "estupida",
            "zorra",
            "zorras",
            "perra",
            "perras",
            "culo",
            "carajo",
            "cojones",
            "pendejo",
            "pendeja",
            "chingar",
            "chingada",
            "chingado",
            "verga",
            "culero",
            "culera",
            "mamon",
            "mamona",
            "hijoputa",
            "hijoputas",
            "capullo");

    private static final List<String> SEVERE_WORDS = List.of(
            "negre",
            "negres",
            "bougnoule",
            "bougnoules",
            "chinetoque",
            "youpin",
            "youpins",
            "nigger",
            "niggers",
            "nigga",
            "niggas",
            "faggot",
            "faggots",
            "maricon",
            "maricones",
            "sudaca",
            "sudacas",
            "negrata",
            "negratas");

    private static final List<String> SEVERE_PHRASES = List.of(
            "je vais te tuer",
            "je vais vous tuer",
            "je vais te violer",
            "tue toi",
            "suicide toi",
            "mort aux",
            "sale arabe",
            "sale juif",
            "sale noir",
            "sale blanc",
            "sale negre",
            "kill yourself",
            "kys",
            "i will kill you",
            "i ll kill you",
            "rape you",
            "go die",
            "te voy a matar",
            "os voy a matar",
            "matate",
            "suicidate",
            "te voy a violar",
            "moro de mierda",
            "negro de mierda",
            "judio de mierda");

    private static final Set<String> WORD_SET = collapsedSet(WORDS);
    private static final Set<String> SEVERE_SET = collapsedSet(SEVERE_WORDS);
    private static final Pattern CONO = Pattern.compile("\\bcoño\\b");

    // severe = injure raciste/homophobe ou menace : ban direct.
    public Result check(String text) {
        String raw = text == null ? "" : text.toLowerCase();
        // « coño » garde son ñ : sans lui, « cono » = cornet, jamais bloqué.
        if (CONO.matcher(raw).find()) {
            return new Result(true, false);
        }
        List<String> tokens = tokens(text);
        String joinedTokens = " " + String.join(" ", tokens) + " ";
        for (String phrase : SEVERE_PHRASES) {
            if (joinedTokens.contains(" " + phrase + " ")) {
                return new Result(true, true);
            }
        }
        boolean blocked = false;
        for (String word : candidateWords(text, tokens)) {
            String flat = collapse(word);
            if (SEVERE_SET.contains(flat)) {
                return new Result(true, true);
            }
            if (WORD_SET.contains(flat)) {
                blocked = true;
            }
        }
        return new Result(blocked, false);
    }

    private Set<String> candidateWords(String text, List<String> tokens) {
        String clean = normalize(text);
        Set<String> out = new LinkedHashSet<>(tokens);
        for (String chunk : clean.split("\\s+")) {
            String joined = chunk.replaceAll("[^a-z]", "");
            if (!joined.isBlank() && !joined.equals(chunk)) {
                out.add(joined);
            }
        }
        StringBuilder run = new StringBuilder();
        for (String token : tokens) {
            if (token.length() == 1) {
                run.append(token);
                if (run.length() > 2) {
                    out.add(run.toString());
                }
            } else {
                run.setLength(0);
            }
        }
        return out;
    }

    private List<String> tokens(String text) {
        return List.of(normalize(text).split("[^a-z]+")).stream()
                .filter(token -> !token.isBlank()).toList();
    }

    private String normalize(String text) {
        String clean = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase();
        StringBuilder out = new StringBuilder();
        for (char c : clean.toCharArray()) {
            out.append(switch (c) {
                case '0' -> 'o';
                case '1' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                default -> c;
            });
        }
        return out.toString();
    }

    private static String collapse(String word) {
        return word.replaceAll("(.)\\1+", "$1");
    }

    private static Set<String> collapsedSet(List<String> words) {
        Set<String> out = new LinkedHashSet<>();
        words.forEach(word -> out.add(collapse(word)));
        return Set.copyOf(out);
    }
}
