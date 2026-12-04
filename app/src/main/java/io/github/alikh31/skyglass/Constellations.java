package io.github.alikh31.skyglass;

import java.util.HashMap;
import java.util.Map;

final class Constellations {
    private Constellations() {}

    private static final Map<String, String> NAMES = new HashMap<>();

    static {
        String[] pairs = {
            "And", "Andromeda", "Ant", "Antlia", "Aps", "Apus", "Aqr", "Aquarius", "Aql", "Aquila", "Ara", "Ara",
            "Ari", "Aries", "Aur", "Auriga", "Boo", "Boötes", "Cae", "Caelum", "Cam", "Camelopardalis",
            "Cnc", "Cancer", "CVn", "Canes Venatici", "CMa", "Canis Major", "CMi", "Canis Minor",
            "Cap", "Capricornus", "Car", "Carina", "Cas", "Cassiopeia", "Cen", "Centaurus", "Cep", "Cepheus",
            "Cet", "Cetus", "Cha", "Chamaeleon", "Cir", "Circinus", "Col", "Columba", "Com", "Coma Berenices",
            "CrA", "Corona Australis", "CrB", "Corona Borealis", "Crv", "Corvus", "Crt", "Crater", "Cru", "Crux",
            "Cyg", "Cygnus", "Del", "Delphinus", "Dor", "Dorado", "Dra", "Draco", "Equ", "Equuleus",
            "Eri", "Eridanus", "For", "Fornax", "Gem", "Gemini", "Gru", "Grus", "Her", "Hercules",
            "Hor", "Horologium", "Hya", "Hydra", "Hyi", "Hydrus", "Ind", "Indus", "Lac", "Lacerta", "Leo", "Leo",
            "LMi", "Leo Minor", "Lep", "Lepus", "Lib", "Libra", "Lup", "Lupus", "Lyn", "Lynx", "Lyr", "Lyra",
            "Men", "Mensa", "Mic", "Microscopium", "Mon", "Monoceros", "Mus", "Musca", "Nor", "Norma",
            "Oct", "Octans", "Oph", "Ophiuchus", "Ori", "Orion", "Pav", "Pavo", "Peg", "Pegasus", "Per", "Perseus",
            "Phe", "Phoenix", "Pic", "Pictor", "Psc", "Pisces", "PsA", "Piscis Austrinus", "Pup", "Puppis",
            "Pyx", "Pyxis", "Ret", "Reticulum", "Sge", "Sagitta", "Sgr", "Sagittarius", "Sco", "Scorpius",
            "Scl", "Sculptor", "Sct", "Scutum", "Ser", "Serpens", "Sex", "Sextans", "Tau", "Taurus",
            "Tel", "Telescopium", "Tri", "Triangulum", "TrA", "Triangulum Australe", "Tuc", "Tucana",
            "UMa", "Ursa Major", "UMi", "Ursa Minor", "Vel", "Vela", "Vir", "Virgo", "Vol", "Volans", "Vul", "Vulpecula",
        };
        for (int i = 0; i < pairs.length; i += 2) NAMES.put(pairs[i], pairs[i + 1]);
    }

    static String name(String abbr) {
        String n = NAMES.get(abbr);
        return n != null ? n.toUpperCase(java.util.Locale.ROOT) : abbr;
    }
}
