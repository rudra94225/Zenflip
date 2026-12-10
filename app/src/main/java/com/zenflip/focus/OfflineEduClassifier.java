package com.zenflip.focus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 100% Offline, Zero-API On-Device YouTube Educational Video Classifier.
 * Works identically on online streams AND downloaded offline YouTube videos in <1ms,
 * even when YouTube hides channel names or subscriber counts in offline mode.
 */
public class OfflineEduClassifier {

    public static class Result {
        public final boolean isEducational;
        public final int confidencePercent;
        public final double rawScore;
        public final String source;
        public final String reason;

        public Result(boolean isEducational, int confidencePercent, double rawScore, String source, String reason) {
            this.isEducational = isEducational;
            this.confidencePercent = confidencePercent;
            this.rawScore = rawScore;
            this.source = source;
            this.reason = reason;
        }
    }

    private static final double DECISION_THRESHOLD = 1.00;

    private static final String[] HARD_NON_EDU_TITLE_OVERRIDES = new String[]{
            "funny moments", "comedy moments", "comedy scenes", "roast", "roasting",
            "memes", "meme", "try not to laugh", "prank", "pranking", "shayari compilation",
            "thug life", "official trailer", "teaser trailer", "full movie", "official music video",
            "gameplay", "1v4 clutch", "pack opening", "whatsapp status", "sigma edit",
            "daily vlog", "full video song", "dj remix", "reaction video"
    };

    private static final String[] EDU_CHANNEL_PRIORS = new String[]{
            "study with sudhir", "physics wallah", "alakh pandey", "pw foundation", "pw jee", "pw neet",
            "ncert wallah", "jeewallah", "neetwallah", "commerce wallah", "ca wallah", "pw",
            "khan academy", "3blue1brown", "veritasium", "kurzgesagt", "apna college", "codewithharry",
            "code with harry", "take u forward", "takeuforward", "striver", "kunal kushwaha", "love babbar",
            "vedantu", "unacademy", "allen", "magnet brains", "dear sir", "english academy", "learnohub",
            "gate smashers", "jenny s lectures", "jennys lectures", "neso academy", "mit opencourseware",
            "freecodecamp", "cs50", "organic chemistry tutor", "professor leonard", "crashcourse",
            "crash course", "physics galaxy", "mohit tyagi", "competishun", "sakshi vora", "bharat panchal",
            "abhishek sahu", "arvind academy", "sunil panda", "rajat arora", "drishti ias",
            "studyiq", "study iq", "ninja nerd", "amoeba sisters", "bytebytego", "traversy media",
            "fireship", "coding in flow", "paul mcwhorter", "engineering mindset", "statquest",
            "knowledgegate", "mathongo", "radhika classes", "sunil jangra", "sourabh raina",
            "sachin sir physics", "amplify learning", "gravity circle", "pankaj sir", "garima goel",
            "yash maheshwari", "neha agrawal", "dynamic vidyapeeth", "backbenchers academy",
            "hindi adhyapak", "a4s hub", "shobhit nirwan", "edumantra", "simran sahni", "shipra mishra",
            "cbse class videos", "eduniti", "harvard", "stanford", "nptel", "ted ed", "numberphile",
            "computerphile", "smartereveryday", "minutephysics", "mark rober", "real engineering",
            "branch education", "oversimplified", "networkchuck", "supersimpledev", "stevdza san",
            "aleena rais", "ocean english", "hybrid calisthenics", "merve", "abao in tokyo",
            "james scholz", "great learning", "simplilearn", "edureka", "bro code",
            "programming with mosh", "web dev simplified", "the coding train", "sentdex",
            "two minute papers", "economics on your tips", "adda247", "wifistudy", "exampur",
            "rojgar with ankit", "khan gs research", "vikas divyakirti", "ojha sir",
            "ashish arora", "nv sir", "motion education", "java brains", "telusko", "chai aur code",
            "harkirat singh", "jenny lectures", "abdul bari", "ezsnippet", "sheryians coding",
            "next toppers", "prashant kirad", "digraj singh rajput", "english with rani mam",
            "sankalp bharat", "adda 247", "byju", "toppr", "doubtnut", "tarun sir", "mr sir",
            "rajwant sir", "saleem sir", "sachin sir", "rohit agrawal", "om pandey", "ra sir"
    };

    private static final String[] NON_EDU_CHANNEL_PRIORS = new String[]{
            "mrbeast", "techno gamerz", "carryminati", "triggered insaan", "fukra insaan", "sourav joshi",
            "total gaming", "jonathan gaming", "dynamo gaming", "mythpat", "gamerfleet", "elvish yadav",
            "t series", "tseries", "sony music", "zee music", "speed records", "wave music", "goldmines",
            "sony sab", "set india", "netflix india", "amazon prime video", "crunchyroll", "star sports",
            "jiocinema", "wwe", "marvel entertainment", "failarmy", "sidemen", "ishowspeed", "round2hell",
            "bb ki vines", "ashish chanchlani", "slayy point", "flying beast", "dilsefoodie", "hungry birds",
            "village cooking", "zach choi", "lofi girl", "zoom tv", "techburner", "mrwhosetheboss",
            "trakin tech", "airrack", "ninja", "tenz", "stopde", "mememandir", "anubhav singh bassi",
            "zakir khan", "samay raina", "harsh beniwal", "amit bhadana", "tanmay bhat", "scout",
            "mortal", "payal gaming", "live insaan", "uk07 rider", "pewdiepie", "markiplier",
            "jacksepticeye", "dude perfect", "logan paul", "gigguk", "ign", "movieclips", "kdrama"
    };

    private static final Map<String, Double> EDU_PHRASES = new HashMap<>();
    private static final Map<String, Double> NON_EDU_PHRASES = new HashMap<>();
    private static final Map<String, Double> EDU_WORDS = new HashMap<>();
    private static final Map<String, Double> NON_EDU_WORDS = new HashMap<>();

    private static final List<PatternWeight> EDU_PATTERNS = new ArrayList<>();
    private static final List<PatternWeight> NON_EDU_PATTERNS = new ArrayList<>();

    private static class PatternWeight {
        final Pattern pattern;
        final double weight;
        final String label;

        PatternWeight(String regex, double weight, String label) {
            this.pattern = Pattern.compile(regex);
            this.weight = weight;
            this.label = label;
        }
    }

    static {
        // Educational multi-word phrases (English + Indian Boards/Competitive + Hinglish)
        EDU_PHRASES.put("one shot", 3.4);
        EDU_PHRASES.put("oneshot", 3.4);
        EDU_PHRASES.put("full chapter", 3.4);
        EDU_PHRASES.put("complete chapter", 3.4);
        EDU_PHRASES.put("line by line", 3.2);
        EDU_PHRASES.put("word by word", 3.0);
        EDU_PHRASES.put("detailed analysis", 2.6);
        EDU_PHRASES.put("character sketch", 3.0);
        EDU_PHRASES.put("question bank", 3.2);
        EDU_PHRASES.put("sample paper", 3.2);
        EDU_PHRASES.put("specimen paper", 3.2);
        EDU_PHRASES.put("previous year", 3.0);
        EDU_PHRASES.put("board exam", 3.2);
        EDU_PHRASES.put("boards 202", 3.0);
        EDU_PHRASES.put("class 12", 3.4);
        EDU_PHRASES.put("class 11", 3.4);
        EDU_PHRASES.put("class 10", 3.4);
        EDU_PHRASES.put("class 9", 3.2);
        EDU_PHRASES.put("12th physics", 3.5);
        EDU_PHRASES.put("12th chemistry", 3.5);
        EDU_PHRASES.put("12th maths", 3.5);
        EDU_PHRASES.put("12th biology", 3.5);
        EDU_PHRASES.put("12th english", 3.5);
        EDU_PHRASES.put("12th computer", 3.5);
        EDU_PHRASES.put("12th board", 3.3);
        EDU_PHRASES.put("isc class", 3.5);
        EDU_PHRASES.put("cbse class", 3.5);
        EDU_PHRASES.put("icse class", 3.5);
        EDU_PHRASES.put("jee main", 3.4);
        EDU_PHRASES.put("jee advanced", 3.5);
        EDU_PHRASES.put("neet ug", 3.5);
        EDU_PHRASES.put("neet pg", 3.5);
        EDU_PHRASES.put("upsc cse", 3.5);
        EDU_PHRASES.put("full course", 3.2);
        EDU_PHRASES.put("crash course", 3.2);
        EDU_PHRASES.put("for beginners", 2.6);
        EDU_PHRASES.put("step by step", 2.3);
        EDU_PHRASES.put("how to solve", 3.0);
        EDU_PHRASES.put("how to write", 2.5);
        EDU_PHRASES.put("solved examples", 3.2);
        EDU_PHRASES.put("solved problems", 3.2);
        EDU_PHRASES.put("worked examples", 3.2);
        EDU_PHRASES.put("important questions", 3.2);
        EDU_PHRASES.put("most expected", 2.8);
        EDU_PHRASES.put("ncert solutions", 3.5);
        EDU_PHRASES.put("study with me", 3.4);
        EDU_PHRASES.put("pomodoro", 2.8);
        EDU_PHRASES.put("deep focus", 2.4);
        EDU_PHRASES.put("spoken english", 3.0);
        EDU_PHRASES.put("english grammar", 3.4);
        EDU_PHRASES.put("english literature", 3.4);
        EDU_PHRASES.put("english language", 3.0);
        EDU_PHRASES.put("organic chemistry", 3.6);
        EDU_PHRASES.put("physical chemistry", 3.6);
        EDU_PHRASES.put("inorganic chemistry", 3.6);
        EDU_PHRASES.put("computer science", 3.4);
        EDU_PHRASES.put("boolean algebra", 3.5);
        EDU_PHRASES.put("linear algebra", 3.5);
        EDU_PHRASES.put("differential equations", 3.5);
        EDU_PHRASES.put("data structures", 3.4);
        EDU_PHRASES.put("dynamic programming", 3.4);
        EDU_PHRASES.put("operating systems", 3.2);
        EDU_PHRASES.put("computer networks", 3.2);
        EDU_PHRASES.put("machine learning", 3.2);
        EDU_PHRASES.put("neural networks", 3.2);
        EDU_PHRASES.put("system design", 3.0);
        EDU_PHRASES.put("web development", 3.0);
        EDU_PHRASES.put("app development", 3.0);
        EDU_PHRASES.put("circuit diagram", 3.0);
        EDU_PHRASES.put("working principle", 3.0);
        EDU_PHRASES.put("faraday", 3.0);
        EDU_PHRASES.put("schrodinger", 3.2);
        EDU_PHRASES.put("bayes theorem", 3.4);
        EDU_PHRASES.put("binomial theorem", 3.4);
        EDU_PHRASES.put("periodic table", 3.2);
        EDU_PHRASES.put("named reactions", 3.4);
        EDU_PHRASES.put("raoult", 3.2);
        EDU_PHRASES.put("colligative properties", 3.4);
        EDU_PHRASES.put("photoelectric effect", 3.4);
        EDU_PHRASES.put("wave optics", 3.4);
        EDU_PHRASES.put("ray optics", 3.4);
        EDU_PHRASES.put("current electricity", 3.4);
        EDU_PHRASES.put("chemical kinetics", 3.4);
        EDU_PHRASES.put("coordination compounds", 3.4);
        EDU_PHRASES.put("electrostatic", 3.2);
        EDU_PHRASES.put("electromagnetic", 3.2);
        EDU_PHRASES.put("electrochemistry", 3.4);
        EDU_PHRASES.put("rotational motion", 3.3);
        EDU_PHRASES.put("laws of motion", 3.3);
        EDU_PHRASES.put("work energy", 3.2);
        EDU_PHRASES.put("modern physics", 3.4);
        EDU_PHRASES.put("human physiology", 3.3);
        EDU_PHRASES.put("indian polity", 3.4);
        EDU_PHRASES.put("modern history", 3.0);
        EDU_PHRASES.put("national income", 3.0);
        EDU_PHRASES.put("contract act", 3.0);
        EDU_PHRASES.put("ca foundation", 3.4);
        EDU_PHRASES.put("ca inter", 3.4);
        EDU_PHRASES.put("ca final", 3.4);
        EDU_PHRASES.put("practical viva", 3.2);
        EDU_PHRASES.put("in 1 video", 2.5);
        EDU_PHRASES.put("in one video", 2.5);
        EDU_PHRASES.put("full revision", 3.0);
        EDU_PHRASES.put("complete revision", 3.2);
        EDU_PHRASES.put("quick revision", 3.2);
        EDU_PHRASES.put("complete syllabus", 3.2);
        EDU_PHRASES.put("formula sheet", 3.2);
        EDU_PHRASES.put("exam prep", 3.0);
        EDU_PHRASES.put("exam preparation", 3.0);
        EDU_PHRASES.put("ki taiyari", 2.8);
        EDU_PHRASES.put("ki tayari", 2.8);
        EDU_PHRASES.put("ek shot", 3.0);
        EDU_PHRASES.put("visually explained", 2.6);
        EDU_PHRASES.put("made simple", 2.2);
        EDU_PHRASES.put("logic gates", 3.2);
        EDU_PHRASES.put("flame sensor", 2.8);
        EDU_PHRASES.put("arduino uno", 3.0);
        EDU_PHRASES.put("555 timer", 3.2);
        EDU_PHRASES.put("command line", 2.8);
        EDU_PHRASES.put("shell scripting", 3.0);
        EDU_PHRASES.put("realtime database", 3.0);
        EDU_PHRASES.put("accessibilityservice", 3.2);
        EDU_PHRASES.put("android studio", 3.0);
        EDU_PHRASES.put("transformation of sentences", 3.5);
        EDU_PHRASES.put("active and passive", 3.2);
        EDU_PHRASES.put("direct and indirect", 3.2);
        EDU_PHRASES.put("daily use sentences", 2.8);
        EDU_PHRASES.put("fluent english", 2.6);
        EDU_PHRASES.put("graph theory", 3.4);
        EDU_PHRASES.put("discrete mathematics", 3.5);
        EDU_PHRASES.put("complex numbers", 3.3);
        EDU_PHRASES.put("matrices and determinants", 3.6);
        EDU_PHRASES.put("vectors and 3d", 3.5);
        EDU_PHRASES.put("moving charges", 3.2);
        EDU_PHRASES.put("alternating current", 3.2);
        EDU_PHRASES.put("dual nature", 3.2);
        EDU_PHRASES.put("semiconductor", 3.0);
        EDU_PHRASES.put("pn junction", 3.2);
        EDU_PHRASES.put("aldehydes ketones", 3.5);
        EDU_PHRASES.put("carboxylic acids", 3.5);
        EDU_PHRASES.put("alcohols phenols", 3.5);
        EDU_PHRASES.put("haloalkanes", 3.5);
        EDU_PHRASES.put("biomolecules", 3.3);
        EDU_PHRASES.put("indian history", 3.0);
        EDU_PHRASES.put("hindi vyakaran", 3.4);
        EDU_PHRASES.put("macbeth act", 3.6);
        EDU_PHRASES.put("tempest act", 3.6);
        EDU_PHRASES.put("prism rhapsody", 3.4);
        EDU_PHRASES.put("prism and rhapsody", 3.6);
        EDU_PHRASES.put("there will come soft rains", 3.5);
        EDU_PHRASES.put("the medicine bag", 3.5);
        EDU_PHRASES.put("small towns and the river", 3.5);
        EDU_PHRASES.put("death be not proud", 3.5);
        EDU_PHRASES.put("satyajit ray indigo", 3.4);
        EDU_PHRASES.put("mahamarathon", 3.0);
        EDU_PHRASES.put("marathon class", 3.2);
        EDU_PHRASES.put("unseen passage", 3.2);
        EDU_PHRASES.put("mock test", 3.0);

        // Non-Educational multi-word phrases
        NON_EDU_PHRASES.put("official trailer", -4.2);
        NON_EDU_PHRASES.put("teaser trailer", -4.2);
        NON_EDU_PHRASES.put("official teaser", -4.0);
        NON_EDU_PHRASES.put("official music video", -4.5);
        NON_EDU_PHRASES.put("full video song", -4.5);
        NON_EDU_PHRASES.put("lyrical video", -4.0);
        NON_EDU_PHRASES.put("full movie", -4.5);
        NON_EDU_PHRASES.put("hindi dubbed", -3.8);
        NON_EDU_PHRASES.put("best scenes", -3.6);
        NON_EDU_PHRASES.put("fight scene", -3.8);
        NON_EDU_PHRASES.put("funny moments", -4.2);
        NON_EDU_PHRASES.put("comedy moments", -4.2);
        NON_EDU_PHRASES.put("comedy scenes", -4.2);
        NON_EDU_PHRASES.put("funny clips", -4.0);
        NON_EDU_PHRASES.put("funny video", -3.8);
        NON_EDU_PHRASES.put("try not to laugh", -4.5);
        NON_EDU_PHRASES.put("stand up comedy", -4.2);
        NON_EDU_PHRASES.put("comedy sketch", -4.0);
        NON_EDU_PHRASES.put("roasting", -3.8);
        NON_EDU_PHRASES.put("prank on", -4.0);
        NON_EDU_PHRASES.put("pranking", -4.0);
        NON_EDU_PHRASES.put("gone wrong", -3.5);
        NON_EDU_PHRASES.put("daily vlog", -4.0);
        NON_EDU_PHRASES.put("family reaction", -3.8);
        NON_EDU_PHRASES.put("morning routine", -3.0);
        NON_EDU_PHRASES.put("room tour", -2.8);
        NON_EDU_PHRASES.put("setup tour", -3.0);
        NON_EDU_PHRASES.put("pack opening", -4.0);
        NON_EDU_PHRASES.put("lucky spin", -3.8);
        NON_EDU_PHRASES.put("rank push", -3.8);
        NON_EDU_PHRASES.put("live stream", -2.2);
        NON_EDU_PHRASES.put("1v4 clutch", -4.2);
        NON_EDU_PHRASES.put("drop test", -3.8);
        NON_EDU_PHRASES.put("camera test", -2.6);
        NON_EDU_PHRASES.put("mystery box", -3.8);
        NON_EDU_PHRASES.put("mystery tech", -3.4);
        NON_EDU_PHRASES.put("hide and seek", -4.2);
        NON_EDU_PHRASES.put("24 hours", -3.6);
        NON_EDU_PHRASES.put("100 hours", -3.6);
        NON_EDU_PHRASES.put("eating only", -3.8);
        NON_EDU_PHRASES.put("spiciest noodles", -3.8);
        NON_EDU_PHRASES.put("street food", -3.5);
        NON_EDU_PHRASES.put("mukbang", -4.2);
        NON_EDU_PHRASES.put("eating sounds", -4.0);
        NON_EDU_PHRASES.put("ghost sightings", -3.8);
        NON_EDU_PHRASES.put("horror stories", -3.6);
        NON_EDU_PHRASES.put("horror movie", -4.0);
        NON_EDU_PHRASES.put("movie explained", -3.8);
        NON_EDU_PHRASES.put("lofi hip hop", -3.8);
        NON_EDU_PHRASES.put("beats to relax", -3.8);
        NON_EDU_PHRASES.put("24 7", -3.6);
        NON_EDU_PHRASES.put("jukebox", -4.2);
        NON_EDU_PHRASES.put("nonstop", -3.0);
        NON_EDU_PHRASES.put("dj remix", -4.2);
        NON_EDU_PHRASES.put("hit songs", -4.2);
        NON_EDU_PHRASES.put("sad songs", -4.2);
        NON_EDU_PHRASES.put("lofi songs", -4.2);
        NON_EDU_PHRASES.put("romantic songs", -4.2);
        NON_EDU_PHRASES.put("slowed reverb", -4.2);
        NON_EDU_PHRASES.put("whatsapp status", -4.2);
        NON_EDU_PHRASES.put("sigma edit", -4.2);
        NON_EDU_PHRASES.put("attitude status", -4.2);
        NON_EDU_PHRASES.put("crash compilation", -4.2);
        NON_EDU_PHRASES.put("fails compilation", -4.2);
        NON_EDU_PHRASES.put("memes compilation", -4.2);
        NON_EDU_PHRASES.put("dank memes", -4.2);
        NON_EDU_PHRASES.put("best goals", -4.0);
        NON_EDU_PHRASES.put("football skills", -4.0);
        NON_EDU_PHRASES.put("match highlights", -4.0);
        NON_EDU_PHRASES.put("century highlights", -4.0);
        NON_EDU_PHRASES.put("final over", -3.8);
        NON_EDU_PHRASES.put("raw highlights", -4.0);
        NON_EDU_PHRASES.put("reacting to", -3.8);
        NON_EDU_PHRASES.put("crazy reaction", -3.8);
        NON_EDU_PHRASES.put("celebrity gossip", -4.2);
        NON_EDU_PHRASES.put("bollywood news", -4.0);
        NON_EDU_PHRASES.put("wedding dance", -4.0);
        NON_EDU_PHRASES.put("viral video", -3.6);
        NON_EDU_PHRASES.put("street magic", -3.6);
        NON_EDU_PHRASES.put("anime openings", -3.8);
        NON_EDU_PHRASES.put("best fight", -3.6);
        NON_EDU_PHRASES.put("attack strategy", -3.0);
        NON_EDU_PHRASES.put("town hall", -3.6);
        NON_EDU_PHRASES.put("base attack", -3.6);
        NON_EDU_PHRASES.put("new season", -3.2);
        NON_EDU_PHRASES.put("budget gaming", -3.0);
        NON_EDU_PHRASES.put("gaming phone", -3.4);
        NON_EDU_PHRASES.put("gaming pc", -3.2);
        NON_EDU_PHRASES.put("rage moments", -4.0);
        NON_EDU_PHRASES.put("blunders funny", -3.8);
        NON_EDU_PHRASES.put("full episode", -3.8);
        NON_EDU_PHRASES.put("taarak mehta", -4.5);
        NON_EDU_PHRASES.put("kapil sharma", -4.5);
        NON_EDU_PHRASES.put("bigg boss", -4.5);
        NON_EDU_PHRASES.put("panchayat season", -4.2);
        NON_EDU_PHRASES.put("solo leveling", -3.8);
        NON_EDU_PHRASES.put("attack on titan", -3.8);
        NON_EDU_PHRASES.put("watch order", -2.8);
        NON_EDU_PHRASES.put("fc mobile", -3.8);
        NON_EDU_PHRASES.put("k drama", -4.2);
        NON_EDU_PHRASES.put("kdrama", -4.2);
        NON_EDU_PHRASES.put("shayari", -3.0);

        // Educational Unigrams
        EDU_WORDS.put("lecture", 2.5);
        EDU_WORDS.put("lectures", 2.5);
        EDU_WORDS.put("lec", 2.2);
        EDU_WORDS.put("tutorial", 2.4);
        EDU_WORDS.put("tutorials", 2.4);
        EDU_WORDS.put("ncert", 3.0);
        EDU_WORDS.put("isc", 2.9);
        EDU_WORDS.put("cbse", 2.9);
        EDU_WORDS.put("icse", 2.9);
        EDU_WORDS.put("jee", 2.8);
        EDU_WORDS.put("neet", 2.8);
        EDU_WORDS.put("upsc", 2.8);
        EDU_WORDS.put("gate", 2.2);
        EDU_WORDS.put("ias", 2.5);
        EDU_WORDS.put("pyq", 2.9);
        EDU_WORDS.put("pyqs", 2.9);
        EDU_WORDS.put("mcq", 2.6);
        EDU_WORDS.put("mcqs", 2.6);
        EDU_WORDS.put("chapter", 2.4);
        EDU_WORDS.put("ch", 1.5);
        EDU_WORDS.put("syllabus", 2.6);
        EDU_WORDS.put("revision", 2.6);
        EDU_WORDS.put("derivation", 2.8);
        EDU_WORDS.put("derivations", 2.8);
        EDU_WORDS.put("numerical", 2.7);
        EDU_WORDS.put("numericals", 2.7);
        EDU_WORDS.put("theorem", 2.8);
        EDU_WORDS.put("formula", 2.5);
        EDU_WORDS.put("formulas", 2.5);
        EDU_WORDS.put("equation", 2.4);
        EDU_WORDS.put("equations", 2.4);
        EDU_WORDS.put("physics", 2.7);
        EDU_WORDS.put("chemistry", 2.7);
        EDU_WORDS.put("chem", 2.3);
        EDU_WORDS.put("mathematics", 2.7);
        EDU_WORDS.put("maths", 2.6);
        EDU_WORDS.put("math", 2.3);
        EDU_WORDS.put("calculus", 2.8);
        EDU_WORDS.put("algebra", 2.6);
        EDU_WORDS.put("geometry", 2.6);
        EDU_WORDS.put("trigonometry", 2.7);
        EDU_WORDS.put("trigo", 2.5);
        EDU_WORDS.put("integration", 2.7);
        EDU_WORDS.put("integrals", 2.7);
        EDU_WORDS.put("differentiation", 2.7);
        EDU_WORDS.put("derivatives", 2.6);
        EDU_WORDS.put("probability", 2.5);
        EDU_WORDS.put("matrices", 2.7);
        EDU_WORDS.put("matrix", 2.4);
        EDU_WORDS.put("determinants", 2.7);
        EDU_WORDS.put("vectors", 2.5);
        EDU_WORDS.put("capacitance", 2.8);
        EDU_WORDS.put("capacitor", 2.6);
        EDU_WORDS.put("kinematics", 2.8);
        EDU_WORDS.put("gravitation", 2.7);
        EDU_WORDS.put("biology", 2.6);
        EDU_WORDS.put("anatomy", 2.5);
        EDU_WORDS.put("photosynthesis", 2.8);
        EDU_WORDS.put("genetics", 2.6);
        EDU_WORDS.put("ecology", 2.5);
        EDU_WORDS.put("economics", 2.5);
        EDU_WORDS.put("macroeconomics", 2.8);
        EDU_WORDS.put("microeconomics", 2.8);
        EDU_WORDS.put("accountancy", 2.8);
        EDU_WORDS.put("polity", 2.7);
        EDU_WORDS.put("grammar", 2.8);
        EDU_WORDS.put("prepositions", 2.8);
        EDU_WORDS.put("tenses", 2.7);
        EDU_WORDS.put("essay", 2.2);
        EDU_WORDS.put("summary", 1.8);
        EDU_WORDS.put("explanation", 2.2);
        EDU_WORDS.put("explained", 1.6);
        EDU_WORDS.put("analysis", 1.6);
        EDU_WORDS.put("macbeth", 2.9);
        EDU_WORDS.put("shakespeare", 2.6);
        EDU_WORDS.put("tempest", 2.6);
        EDU_WORDS.put("poem", 2.2);
        EDU_WORDS.put("poetry", 2.2);
        EDU_WORDS.put("prose", 2.4);
        EDU_WORDS.put("java", 2.4);
        EDU_WORDS.put("python", 2.4);
        EDU_WORDS.put("kotlin", 2.4);
        EDU_WORDS.put("javascript", 2.4);
        EDU_WORDS.put("html", 2.2);
        EDU_WORDS.put("css", 2.1);
        EDU_WORDS.put("sql", 2.5);
        EDU_WORDS.put("dbms", 2.9);
        EDU_WORDS.put("normalization", 2.8);
        EDU_WORDS.put("algorithm", 2.6);
        EDU_WORDS.put("algorithms", 2.6);
        EDU_WORDS.put("multithreading", 2.8);
        EDU_WORDS.put("backpropagation", 2.8);
        EDU_WORDS.put("coding", 2.3);
        EDU_WORDS.put("programming", 2.5);
        EDU_WORDS.put("dsa", 2.6);
        EDU_WORDS.put("stl", 2.4);
        EDU_WORDS.put("leetcode", 2.4);
        EDU_WORDS.put("github", 2.2);
        EDU_WORDS.put("git", 1.8);
        EDU_WORDS.put("linux", 2.3);
        EDU_WORDS.put("termux", 2.2);
        EDU_WORDS.put("firebase", 2.3);
        EDU_WORDS.put("arduino", 2.5);
        EDU_WORDS.put("microcontroller", 2.7);
        EDU_WORDS.put("circuit", 2.3);
        EDU_WORDS.put("transistor", 2.5);
        EDU_WORDS.put("transistors", 2.5);
        EDU_WORDS.put("diode", 2.6);
        EDU_WORDS.put("quantum", 2.3);
        EDU_WORDS.put("relativity", 2.5);
        EDU_WORDS.put("thermodynamics", 2.8);
        EDU_WORDS.put("optics", 2.7);
        EDU_WORDS.put("magnetism", 2.7);
        EDU_WORDS.put("kinetics", 2.7);
        EDU_WORDS.put("amines", 2.8);
        EDU_WORDS.put("alcohols", 2.6);
        EDU_WORDS.put("phenols", 2.8);
        EDU_WORDS.put("ethers", 2.8);
        EDU_WORDS.put("vyakaran", 2.9);
        EDU_WORDS.put("samas", 2.8);
        EDU_WORDS.put("alankar", 2.8);
        EDU_WORDS.put("padhai", 2.5);
        EDU_WORDS.put("kaksha", 2.6);
        EDU_WORDS.put("course", 2.1);
        EDU_WORDS.put("lesson", 2.3);
        EDU_WORDS.put("lessons", 2.3);
        EDU_WORDS.put("study", 1.9);
        EDU_WORDS.put("studying", 2.0);
        EDU_WORDS.put("exam", 2.3);
        EDU_WORDS.put("exams", 2.3);
        EDU_WORDS.put("boards", 2.3);
        EDU_WORDS.put("notes", 2.0);
        EDU_WORDS.put("solution", 1.9);
        EDU_WORDS.put("solutions", 2.2);
        EDU_WORDS.put("solved", 2.1);
        EDU_WORDS.put("exercise", 1.8);
        EDU_WORDS.put("viva", 2.5);
        EDU_WORDS.put("practical", 2.0);
        EDU_WORDS.put("specimen", 2.5);
        EDU_WORDS.put("usmle", 2.8);
        EDU_WORDS.put("mbbs", 2.4);
        EDU_WORDS.put("icai", 2.8);
        EDU_WORDS.put("class", 1.6);
        EDU_WORDS.put("classes", 1.8);
        EDU_WORDS.put("classroom", 2.2);
        EDU_WORDS.put("academy", 1.9);
        EDU_WORDS.put("university", 2.0);
        EDU_WORDS.put("professor", 2.0);
        EDU_WORDS.put("homework", 2.4);
        EDU_WORDS.put("assignment", 2.3);
        EDU_WORDS.put("worksheet", 2.5);
        EDU_WORDS.put("workbook", 2.5);
        EDU_WORDS.put("textbook", 2.6);
        EDU_WORDS.put("concepts", 2.0);
        EDU_WORDS.put("concept", 1.9);
        EDU_WORDS.put("fundamentals", 2.3);
        EDU_WORDS.put("basics", 1.8);
        EDU_WORDS.put("beginner", 1.7);
        EDU_WORDS.put("beginners", 1.8);
        EDU_WORDS.put("llms", 2.2);
        EDU_WORDS.put("documentary", 1.6);
        EDU_WORDS.put("history", 1.6);
        EDU_WORDS.put("geography", 2.3);
        EDU_WORDS.put("civics", 2.5);
        EDU_WORDS.put("botany", 2.7);
        EDU_WORDS.put("zoology", 2.7);
        EDU_WORDS.put("biochemistry", 2.8);
        EDU_WORDS.put("pharmacology", 2.8);
        EDU_WORDS.put("pathology", 2.7);
        EDU_WORDS.put("12th", 2.2);
        EDU_WORDS.put("11th", 2.2);
        EDU_WORDS.put("10th", 2.0);
        EDU_WORDS.put("sir", 1.1);
        EDU_WORDS.put("wallah", 2.5);
        EDU_WORDS.put("sudhir", 2.4);

        // Non-Educational Unigrams
        NON_EDU_WORDS.put("gameplay", -3.2);
        NON_EDU_WORDS.put("gaming", -2.4);
        NON_EDU_WORDS.put("gamer", -2.6);
        NON_EDU_WORDS.put("gta", -3.4);
        NON_EDU_WORDS.put("minecraft", -3.2);
        NON_EDU_WORDS.put("bgmi", -3.5);
        NON_EDU_WORDS.put("pubg", -3.5);
        NON_EDU_WORDS.put("valorant", -3.4);
        NON_EDU_WORDS.put("fortnite", -3.4);
        NON_EDU_WORDS.put("freefire", -3.4);
        NON_EDU_WORDS.put("roblox", -3.2);
        NON_EDU_WORDS.put("fifa", -2.8);
        NON_EDU_WORDS.put("clash", -2.4);
        NON_EDU_WORDS.put("clutch", -2.6);
        NON_EDU_WORDS.put("montage", -3.2);
        NON_EDU_WORDS.put("booyah", -3.4);
        NON_EDU_WORDS.put("conqueror", -2.6);
        NON_EDU_WORDS.put("ovr", -2.6);
        NON_EDU_WORDS.put("unboxing", -2.4);
        NON_EDU_WORDS.put("vlog", -3.2);
        NON_EDU_WORDS.put("vlogs", -3.2);
        NON_EDU_WORDS.put("vlogger", -3.2);
        NON_EDU_WORDS.put("prank", -3.4);
        NON_EDU_WORDS.put("pranks", -3.4);
        NON_EDU_WORDS.put("roast", -3.2);
        NON_EDU_WORDS.put("roasts", -3.2);
        NON_EDU_WORDS.put("comedy", -3.2);
        NON_EDU_WORDS.put("funny", -2.8);
        NON_EDU_WORDS.put("meme", -3.2);
        NON_EDU_WORDS.put("memes", -3.2);
        NON_EDU_WORDS.put("cringe", -3.0);
        NON_EDU_WORDS.put("parody", -3.2);
        NON_EDU_WORDS.put("vines", -3.2);
        NON_EDU_WORDS.put("sketch", -2.2);
        NON_EDU_WORDS.put("trailer", -3.2);
        NON_EDU_WORDS.put("teaser", -3.2);
        NON_EDU_WORDS.put("movie", -3.0);
        NON_EDU_WORDS.put("movies", -3.0);
        NON_EDU_WORDS.put("song", -3.2);
        NON_EDU_WORDS.put("songs", -3.2);
        NON_EDU_WORDS.put("music", -2.2);
        NON_EDU_WORDS.put("remix", -3.2);
        NON_EDU_WORDS.put("mashup", -3.2);
        NON_EDU_WORDS.put("lofi", -2.8);
        NON_EDU_WORDS.put("radio", -2.4);
        NON_EDU_WORDS.put("beats", -2.6);
        NON_EDU_WORDS.put("jukebox", -3.4);
        NON_EDU_WORDS.put("bhojpuri", -3.2);
        NON_EDU_WORDS.put("punjabi", -2.5);
        NON_EDU_WORDS.put("bollywood", -2.6);
        NON_EDU_WORDS.put("anime", -2.8);
        NON_EDU_WORDS.put("amv", -3.4);
        NON_EDU_WORDS.put("episode", -2.6);
        NON_EDU_WORDS.put("season", -2.2);
        NON_EDU_WORDS.put("highlights", -3.0);
        NON_EDU_WORDS.put("ipl", -3.2);
        NON_EDU_WORDS.put("cricket", -2.6);
        NON_EDU_WORDS.put("wwe", -3.4);
        NON_EDU_WORDS.put("football", -2.4);
        NON_EDU_WORDS.put("striker", -2.4);
        NON_EDU_WORDS.put("messi", -2.8);
        NON_EDU_WORDS.put("ronaldo", -3.0);
        NON_EDU_WORDS.put("kohli", -2.8);
        NON_EDU_WORDS.put("reaction", -2.6);
        NON_EDU_WORDS.put("reacts", -2.8);
        NON_EDU_WORDS.put("challenge", -2.4);
        NON_EDU_WORDS.put("asmr", -3.4);
        NON_EDU_WORDS.put("mukbang", -3.5);
        NON_EDU_WORDS.put("foodie", -3.0);
        NON_EDU_WORDS.put("biryani", -2.6);
        NON_EDU_WORDS.put("gossip", -3.4);
        NON_EDU_WORDS.put("celebrity", -3.0);
        NON_EDU_WORDS.put("paranormal", -3.0);
        NON_EDU_WORDS.put("ghost", -2.6);
        NON_EDU_WORDS.put("horror", -3.0);
        NON_EDU_WORDS.put("scariest", -3.0);
        NON_EDU_WORDS.put("lamborghini", -2.8);
        NON_EDU_WORDS.put("bugatti", -3.0);
        NON_EDU_WORDS.put("viral", -2.2);
        NON_EDU_WORDS.put("trending", -2.0);
        NON_EDU_WORDS.put("status", -2.4);
        NON_EDU_WORDS.put("sigma", -2.8);
        NON_EDU_WORDS.put("reels", -2.8);
        NON_EDU_WORDS.put("tiktoks", -3.0);
        NON_EDU_WORDS.put("tiktok", -3.0);
        NON_EDU_WORDS.put("shorts", -2.2);
        NON_EDU_WORDS.put("rumors", -2.8);
        NON_EDU_WORDS.put("blunders", -2.6);
        NON_EDU_WORDS.put("rage", -2.8);
        NON_EDU_WORDS.put("magic", -2.0);
        NON_EDU_WORDS.put("dance", -2.6);
        NON_EDU_WORDS.put("wedding", -2.8);
        NON_EDU_WORDS.put("party", -2.6);
        NON_EDU_WORDS.put("spicy", -2.4);
        NON_EDU_WORDS.put("spiciest", -2.8);
        NON_EDU_WORDS.put("crazy", -1.8);
        NON_EDU_WORDS.put("insane", -1.8);
        NON_EDU_WORDS.put("impossible", -1.8);
        NON_EDU_WORDS.put("stealing", -2.8);
        NON_EDU_WORDS.put("loot", -2.8);
        NON_EDU_WORDS.put("crunchyroll", -3.4);
        NON_EDU_WORDS.put("netflix", -2.8);
        NON_EDU_WORDS.put("cinema", -2.8);
        NON_EDU_WORDS.put("superhero", -2.6);
        NON_EDU_WORDS.put("gana", -3.2);
        NON_EDU_WORDS.put("masti", -2.8);

        // Structural Academic Regex Patterns (including short offline titles like "L1", "L 02", "Ch 3")
        EDU_PATTERNS.add(new PatternWeight("\\b(ch|chapter|unit|module|lec|lecture|lesson|ex|exercise)\\s*\\d+(\\.\\d+)?\\b", 3.1, "chapter/lecture #"));
        EDU_PATTERNS.add(new PatternWeight("\\bl\\s*0?\\d{1,2}\\b", 2.4, "lecture code"));
        EDU_PATTERNS.add(new PatternWeight("\\bact\\s*\\d+\\s*scene\\s*\\d+\\b", 3.6, "literature act/scene"));
        EDU_PATTERNS.add(new PatternWeight("\\bclass\\s*(9|10|11|12)(th)?\\b", 3.4, "class grade"));
        EDU_PATTERNS.add(new PatternWeight("\\b(9|10|11|12)th\\s*(class|board|boards|physics|chem|chemistry|math|maths|bio|biology|english|isc|cbse|icse)\\b", 3.5, "board subject"));
        EDU_PATTERNS.add(new PatternWeight("\\b(isc|cbse|icse|ncert|jee|neet|upsc|gate|usmle|mcat)\\b", 2.7, "exam tag"));
        EDU_PATTERNS.add(new PatternWeight("\\b(1nf|2nf|3nf|bcnf|tcp|osi|ydse|lcr|stl|oop|oops|sql|dsa|emi|ac\\s*circuit)\\b", 2.8, "technical concept"));

        // Structural Entertainment Regex Patterns
        NON_EDU_PATTERNS.add(new PatternWeight("\\b(s\\d+\\s*e\\d+|season\\s*\\d+\\s*(ep|episode)\\s*\\d+)\\b", -3.6, "series episode"));
        NON_EDU_PATTERNS.add(new PatternWeight("\\b(ep|episode)\\s*\\d{2,4}\\b", -3.0, "TV/show episode"));
        NON_EDU_PATTERNS.add(new PatternWeight("\\b(1v\\d|2v\\d|4k\\s*amv|full\\s*hd\\s*movie)\\b", -3.8, "gaming/amv"));
        NON_EDU_PATTERNS.add(new PatternWeight("\\b\\d+\\s*(hours?|days?)\\s*(in|inside|eating|surviving|survived|challenge)\\b", -3.4, "challenge video"));
        NON_EDU_PATTERNS.add(new PatternWeight("\\bvs\\b.*\\b(drop\\s*test|fight|highlights|rap\\s*battle|roast)\\b", -3.4, "vs entertainment"));
        NON_EDU_PATTERNS.add(new PatternWeight("\\b(top\\s*\\d+|best\\s*\\d+)\\b.*\\b(memes|songs|scenes|goals|kills|fails|scariest|ghost|anime|phones)\\b", -3.5, "top-N entertainment"));
    }

    public static Result classify(String title,
                                  String channel,
                                  String metadataContext,
                                  List<String> userWhitelist,
                                  List<String> extraCandidates) {
        String normTitle = YouTubeChannelInspector.normalize(title);
        String normChannel = YouTubeChannelInspector.normalize(channel);
        String normCtx = YouTubeChannelInspector.normalize(metadataContext);
        String fullText = (normTitle + " " + normChannel + " " + normCtx).trim();

        boolean hardNonEduTitle = false;
        String hardNonEduHit = "";
        for (String override : HARD_NON_EDU_TITLE_OVERRIDES) {
            if (normTitle.contains(override)) {
                hardNonEduTitle = true;
                hardNonEduHit = override;
                break;
            }
        }

        // Layer 1: User Study Channel Whitelist (instant EDU unless explicit roast/meme/funny clip title)
        if (!hardNonEduTitle && userWhitelist != null && !userWhitelist.isEmpty()) {
            String wlMatch = matchWhitelist(normChannel, extraCandidates, userWhitelist);
            if (wlMatch != null) {
                return new Result(true, 99, 10.0, "WHITELIST", "Study channel: " + wlMatch);
            }
        }

        double score = 0.0;
        List<String> posReasons = new ArrayList<>();
        List<String> negReasons = new ArrayList<>();

        // Layer 2: Curated Channel Priors
        for (String eduCh : EDU_CHANNEL_PRIORS) {
            if (eduCh.length() >= 3 && (normChannel.contains(eduCh) || fullText.contains(eduCh))) {
                score += 3.2;
                posReasons.add("channel:" + eduCh);
                break;
            }
        }
        for (String nonEduCh : NON_EDU_CHANNEL_PRIORS) {
            if (normChannel.contains(nonEduCh) || normTitle.contains(nonEduCh)) {
                score -= 3.6;
                negReasons.add("channel:" + nonEduCh);
                break;
            }
        }

        // Layer 3A: Weighted Phrase Matching
        for (Map.Entry<String, Double> e : EDU_PHRASES.entrySet()) {
            String p = e.getKey();
            if (normTitle.contains(p)) {
                score += e.getValue() * 1.15;
                if (posReasons.size() < 4) posReasons.add(p);
            } else if (fullText.contains(p)) {
                score += e.getValue() * 0.85;
                if (posReasons.size() < 4) posReasons.add(p);
            }
        }
        for (Map.Entry<String, Double> e : NON_EDU_PHRASES.entrySet()) {
            String p = e.getKey();
            if (normTitle.contains(p)) {
                score += e.getValue() * 1.25;
                if (negReasons.size() < 4) negReasons.add(p);
            } else if (fullText.contains(p)) {
                score += e.getValue() * 0.85;
                if (negReasons.size() < 4) negReasons.add(p);
            }
        }

        // Layer 3B: Weighted Unigram Matching
        Set<String> titleTokens = tokenize(normTitle);
        Set<String> otherTokens = tokenize(normChannel + " " + normCtx);
        otherTokens.removeAll(titleTokens);

        for (String tok : titleTokens) {
            Double ew = EDU_WORDS.get(tok);
            if (ew != null) {
                score += ew;
                if (posReasons.size() < 4) posReasons.add(tok);
            }
            Double nw = NON_EDU_WORDS.get(tok);
            if (nw != null) {
                score += nw * 1.15;
                if (negReasons.size() < 4) negReasons.add(tok);
            }
        }
        for (String tok : otherTokens) {
            Double ew = EDU_WORDS.get(tok);
            if (ew != null) score += ew * 0.65;
            Double nw = NON_EDU_WORDS.get(tok);
            if (nw != null) score += nw * 0.65;
        }

        // Layer 4: Structural Regex Detectors
        for (PatternWeight pw : EDU_PATTERNS) {
            if (pw.pattern.matcher(normTitle).find()) {
                score += pw.weight;
                if (posReasons.size() < 4) posReasons.add(pw.label);
            } else if (pw.pattern.matcher(fullText).find()) {
                score += pw.weight * 0.65;
            }
        }
        for (PatternWeight pw : NON_EDU_PATTERNS) {
            if (pw.pattern.matcher(normTitle).find()) {
                score += pw.weight;
                if (negReasons.size() < 4) negReasons.add(pw.label);
            } else if (pw.pattern.matcher(fullText).find()) {
                score += pw.weight * 0.65;
            }
        }

        if (hardNonEduTitle && score > 0.0) {
            score -= 3.5;
            negReasons.add(0, hardNonEduHit);
        }

        boolean isEdu = score >= DECISION_THRESHOLD;
        double probEdu = 1.0 / (1.0 + Math.exp(-(score - 0.45) * 0.55));
        int conf = isEdu
                ? (int) Math.max(55, Math.min(99, Math.round(probEdu * 100.0)))
                : (int) Math.max(55, Math.min(99, Math.round((1.0 - probEdu) * 100.0)));

        String reasonText;
        if (isEdu) {
            reasonText = posReasons.isEmpty() ? "Academic pattern" : String.join(", ", posReasons);
        } else {
            reasonText = negReasons.isEmpty() ? "Non-academic / general video" : String.join(", ", negReasons);
        }

        return new Result(isEdu, conf, score, "OFFLINE_ML", reasonText);
    }

    private static String matchWhitelist(String normChannel, List<String> extraCandidates, List<String> whitelist) {
        if (normChannel != null && !normChannel.isEmpty()) {
            String m = YouTubeChannelInspector.matchAllowedChannel(normChannel, whitelist);
            if (m != null) return m;
        }
        if (extraCandidates != null) {
            for (String cand : extraCandidates) {
                String m = YouTubeChannelInspector.matchAllowedChannel(cand, whitelist);
                if (m != null) return m;
            }
        }
        return null;
    }

    private static Set<String> tokenize(String normText) {
        Set<String> set = new HashSet<>();
        if (normText == null || normText.isEmpty()) return set;
        for (String tok : normText.split(" ")) {
            if (tok.length() >= 2) {
                set.add(tok);
            }
        }
        return set;
    }
}
