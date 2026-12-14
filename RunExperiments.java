import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs the thesis experiments in ONE and writes a short summary.
 * Put this file in the ONE folder (next to one.bat) after running InstallV2.
 *
 *   java RunExperiments.java -any       -> the main experiments again with ANYCAST delivery (a message counts when it reaches ANY rescue phone)
 *   java RunExperiments.java            -> the newest experiments: "range150", "flood150", "decay", "scale" (780 runs; go and do something else)
 *   java RunExperiments.java all        -> also the older ones (finished runs are skipped)
 *   java RunExperiments.java quick      -> 2 layouts per setting, to test (about 1-2 min)
 *   java RunExperiments.java priority   -> one experiment only (names below)
 *   java RunExperiments.java -j 2 all   -> use 2 parallel runs (default: up to 4)
 *
 *   city         10 km x 10 km, ONE HOUR, 950 phones, 10 rescue teams sweeping lanes, message lifetime 1 h; unicast vs anycast, 5 layouts (SLOW)
 *   range150     150 phones at 150/300/600 m: single, tiers 2/4/6, 50% cheaters, all6, random, First Contact, Spray and Wait, Direct Delivery
 *   flood150     150 phones, heavy traffic (about 2900 messages), 300 and 600 m, with 0/20/50% cheaters; shows alert precision
 *   decay        150 phones at 300 m (plus 24 phones at 600 m), rapid battery decay (discovery 0.3, 10, 30 or 100 W): floor none / fixed 5% / lifetime-based
 *   anycast      the same 4x runs, but a message counts as delivered at ANY rescue phone (needs InstallV2 anycast patch)
 *   scale        SAME densities at 4x the size: 4 km x 4 km, 96 or 152 phones, 12 rescuers, 4x the messages;
 *                single vs tiers 2/4/6 vs 50% cheaters vs First Contact
 *   tiers        which copy counts (normal/high/critical) to recommend: 1/2/4, 2/4/6, 1/4/8, 4/6/8, everyone 6,
 *                and 50% cheaters, in normal traffic (24 phones) and heavy traffic (38 and 24 phones)
 *   congested    38 and 24 phones, HEAVY traffic + tiny buffers: single vs tiered copies vs 50% cheaters vs everyone 4
 *   morecopies   38 and 24 phones, normal traffic: everyone gets 1, 2, 4, 6 or 8 copies (can we reach 99%?)
 *   copies       38 and 24 phones: 1 copy vs tiered copies (normal 1, high 2, critical 4), with 0/20/50% cheaters,
 *                everyone-4-copies, plus ONE's Spray and Wait and First Contact
 * (scenario disaster_v3: random battery 0-100%, 5% floor, categories):
 *   density      600 m radio, 2 km x 2 km, 150/60/38/24 survivor phones: ours vs random pick vs First Contact
 *   category     38 phones, heavy traffic: priority off vs on, with 0/20/50% cheater phones
 *   floor3       38 phones: battery-blind vs battery-aware tie-break, each with floor none / fixed 5%
 * OLDER (scenario disaster_v2). Experiments (10 layouts = seeds 1-10 unless stated):
 *   lambda       how long a contact signal counts: memory 9210 s (never forgets), 230, 92, 31 s (300 m)
 *   lambdacheck  same 4 settings on 10 NEW layouts (seeds 11-20) to check the winner
 *   priority     urgent-first + eviction ON vs OFF, 3 buffer sizes, heavy load, 300 m
 *   prioparts    which part of 'priority' helps: ordering+eviction, or the relaxed battery floor?
 *   floor        battery floor: none / fixed 5% / lifetime-based, 300 m
 *   compare      ours vs First Contact, Spray and Wait, Direct Delivery at 150/300/600 m
 *
 * Output: batch_out/summary.txt (paste this back), batch_out/all_runs.csv.
 * Runs already finished are skipped, so you can stop and restart.
 */
public class RunExperiments {

    static class Job {
        String exp, label, name;
        int seed;
        List<String> files = new ArrayList<String>();
        List<String> overrides = new ArrayList<String>();
        Map<String, Double> m = new HashMap<String, Double>();
        boolean ok = false;
        int xmx = 512;
        int n = 150; // number of survivor phones (rescue phones have the next IDs)
    }

    static final String BASE = "disaster_v2.txt", LOAD = "disaster_v2_load.txt";
    static final String BASE3 = "disaster_v3.txt", FLOOD3 = "disaster_v3_flood.txt";
    static final String OUT = "batch_out";
    static Path root;
    static boolean ANY = false; // -any: every job counts a message as delivered at ANY rescue phone

    static Job job(String exp, String label, int seed, boolean load, String... overrides) {
        Job j = new Job();
        j.exp = exp; j.label = label; j.seed = seed;
        j.name = (exp + "_" + label + "_s" + seed).replaceAll("[^A-Za-z0-9_.-]", "");
        j.files.add(BASE);
        if (load) j.files.add(LOAD);
        j.overrides.addAll(Arrays.asList(overrides));
        return j;
    }

    /** v3 scenario with n survivor phones (the world stays 2 km x 2 km). */
    static Job job3(String exp, String label, int seed, boolean flood, int n, String... extra) {
        Job j = new Job();
        j.exp = exp; j.label = label; j.seed = seed; j.n = n;
        j.name = (exp + "_" + label + "_s" + seed).replaceAll("[^A-Za-z0-9_.-]", "");
        j.files.add(BASE3);
        if (flood) j.files.add(FLOOD3);
        j.overrides.add("Group1.nrofHosts = " + n);
        for (int i = 1; i <= (flood ? 6 : 1); i++) {
            j.overrides.add("Events" + i + ".hosts = 0," + n);
            j.overrides.add("Events" + i + ".tohosts = " + n + "," + (n + 3));
        }
        j.overrides.addAll(Arrays.asList(extra));
        return j;
    }

    /** 4x scale: 4 km x 4 km, n survivors, 12 rescuers, 4x (or 24 for flood) message generators. */
    static Job job4(String exp, String label, int seed, boolean flood, int n, String... extra) {
        Job j = new Job();
        j.exp = exp; j.label = label; j.seed = seed; j.n = n;
        j.name = (exp + "_" + label + "_s" + seed).replaceAll("[^A-Za-z0-9_.-]", "");
        j.files.add(BASE3);
        final int rescuers = 12, gens = flood ? 24 : 4;
        j.overrides.add("MovementModel.worldSize = 4000, 4000");
        j.overrides.add("Group1.nrofHosts = " + n);
        j.overrides.add("Group2.nrofHosts = " + rescuers);
        if (flood) j.overrides.add("Group.bufferSize = 2000");
        j.overrides.add("Events.nrof = " + gens);
        for (int i = 1; i <= gens; i++) {
            j.overrides.add("Events" + i + ".class = MessageEventGenerator");
            j.overrides.add("Events" + i + ".prefix = G" + i + "m");
            j.overrides.add("Events" + i + ".hosts = 0," + n);
            j.overrides.add("Events" + i + ".tohosts = " + n + "," + (n + rescuers));
            j.overrides.add("Events" + i + ".time = 0, " + (flood ? 120 : 60));
            j.overrides.add("Events" + i + ".interval = " + (flood ? "1, 1" : "1, 2"));
            j.overrides.add("Events" + i + ".size = 60,250");
        }
        j.overrides.addAll(Arrays.asList(extra));
        return j;
    }

    /** 150 survivor phones, 3 rescuers, 2 km world; optional 24-generator flood (about 2900 messages, 19 per phone). */
    static Job job150(String exp, String label, int seed, boolean flood, int range, String... extra) {
        Job j = new Job();
        j.exp = exp; j.label = label; j.seed = seed;
        j.name = (exp + "_" + label + "_s" + seed).replaceAll("[^A-Za-z0-9_.-]", "");
        j.files.add(BASE3);
        j.overrides.add("btInterface.transmitRange = " + range);
        if (flood) {
            j.overrides.add("Group.bufferSize = 2000");
            j.overrides.add("Events.nrof = 24");
            for (int i = 1; i <= 24; i++) {
                j.overrides.add("Events" + i + ".class = MessageEventGenerator");
                j.overrides.add("Events" + i + ".prefix = G" + i + "m");
                j.overrides.add("Events" + i + ".hosts = 0,150");
                j.overrides.add("Events" + i + ".tohosts = 150,153");
                j.overrides.add("Events" + i + ".time = 0, 120");
                j.overrides.add("Events" + i + ".interval = 1, 1");
                j.overrides.add("Events" + i + ".size = 60,250");
            }
        }
        j.overrides.addAll(Arrays.asList(extra));
        return j;
    }

    /** City scale: 10 km x 10 km, one simulated hour, 10 rescue phones sweeping lanes, message lifetime 1 hour. */
    static Job jobCity(String exp, String label, int seed, int n, boolean anycast, String... extra) {
        Job j = new Job();
        j.exp = exp; j.label = label; j.seed = seed; j.xmx = 1500; j.n = n;
        j.name = (exp + "_" + label + "_s" + seed).replaceAll("[^A-Za-z0-9_.-]", "");
        j.files.add(BASE3);
        final int rescuers = 10;
        j.overrides.add("MovementModel.worldSize = 10000, 10000");
        j.overrides.add("Scenario.endTime = 3600");
        j.overrides.add("Scenario.updateInterval = 1");
        j.overrides.add("Group.msgTtl = 60");
        j.overrides.add("Group1.nrofHosts = " + n);
        j.overrides.add("Group2.nrofHosts = " + rescuers);
        j.overrides.add("Group2.movementModel = SweepMovement");
        j.overrides.add("Group2.speed = 3, 6");
        j.overrides.add("SweepMovement.bands = " + rescuers);
        j.overrides.add("SweepMovement.laneSpacing = 1000");
        j.overrides.add("Events1.hosts = 0," + n);
        j.overrides.add("Events1.tohosts = " + n + "," + (n + rescuers));
        j.overrides.add("Events1.time = 0, 1800");
        j.overrides.add("Events1.interval = 4, 6");
        if (anycast) j.overrides.add("Group.anycastRescueFrom = " + n);
        j.overrides.addAll(Arrays.asList(extra));
        return j;
    }

    static List<Job> build(String exp, int from, int to) {
        List<Job> js = new ArrayList<Job>();
        for (int s = from; s <= to; s++) {
            if (exp.equals("city") && s > 5) continue; // city runs are slow: 5 layouts
            if (exp.equals("lambda") || exp.equals("lambdacheck")) {
                int a = exp.equals("lambda") ? s : s + 10;
                for (String lam : new String[]{"0.0005", "0.02", "0.05", "0.15"}) {
                    // memory = how long a contact signal counts before it is ignored (below 1%)
                    long mem = Math.round(Math.log(100) / Double.parseDouble(lam));
                    js.add(job(exp, "lambda" + lam + "_mem" + mem + "s", a, true, "btInterface.transmitRange = 300",
                        "Group.bufferSize = 5M", "OpportunisticUnicastRouter.lambda = " + lam));
                }
            } else if (exp.equals("priority")) {
                for (String buf : new String[]{"1000", "2000", "4000"}) {
                    for (String on : new String[]{"on", "off"}) {
                        js.add(job(exp, "buf" + buf + "_" + on, s, true, "btInterface.transmitRange = 300",
                            "Group.bufferSize = " + buf,
                            "OpportunisticUnicastRouter.priority = " + (on.equals("on"))));
                    }
                }
            } else if (exp.equals("density")) {
                String[][] routers = {{"ours", "OpportunisticUnicastRouter", "contact"},
                    {"random", "OpportunisticUnicastRouter", "random"}, {"FirstContact", "FirstContactRouter", ""},
                    {"SprayAndWait", "SprayAndWaitRouter", ""}};
                for (int n : new int[]{150, 60, 38, 24}) {
                    for (String[] rt : routers) {
                        List<String> ov = new ArrayList<String>();
                        ov.add("Group.router = " + rt[1]);
                        if (!rt[2].isEmpty()) ov.add("OpportunisticUnicastRouter.scoreMode = " + rt[2]);
                        js.add(job3(exp, "N" + n + "_" + rt[0], s, false, n, ov.toArray(new String[0])));
                    }
                }
            } else if (exp.equals("copies")) {
                final String P = "OpportunisticUnicastRouter.";
                for (int n : new int[]{38, 24}) {
                    js.add(job3(exp, "N" + n + "_single", s, false, n));
                    js.add(job3(exp, "N" + n + "_tiered", s, false, n, P + "copiesHigh = 2", P + "copiesCritical = 4"));
                    for (String c : new String[]{"0.2", "0.5"}) {
                        js.add(job3(exp, "N" + n + "_tiered_cheat" + c, s, false, n, P + "copiesHigh = 2",
                            P + "copiesCritical = 4", "Urgency.cheaterShare = " + c));
                    }
                    js.add(job3(exp, "N" + n + "_all4", s, false, n, P + "copiesNormal = 4", P + "copiesHigh = 4", P + "copiesCritical = 4"));
                    js.add(job3(exp, "N" + n + "_SprayAndWait", s, false, n, "Group.router = SprayAndWaitRouter"));
                    js.add(job3(exp, "N" + n + "_FirstContact", s, false, n, "Group.router = FirstContactRouter"));
                }
            } else if (exp.equals("city")) {
                final String P = "OpportunisticUnicastRouter.";
                String ca = P + "copiesNormal = 2", cb = P + "copiesHigh = 4", cc = P + "copiesCritical = 6";
                for (int n : new int[]{950}) {
                    for (boolean any : new boolean[]{false, true}) {
                        String m = (any ? "anycast" : "unicast") + "_N" + n + "_";
                        js.add(jobCity(exp, m + "single", s, n, any));
                        js.add(jobCity(exp, m + "t246", s, n, any, ca, cb, cc));
                        js.add(jobCity(exp, m + "t246_cheat0.5", s, n, any, ca, cb, cc, "Urgency.cheaterShare = 0.5"));
                        js.add(jobCity(exp, m + "FirstContact", s, n, any, "Group.router = FirstContactRouter"));
                    }
                }
            } else if (exp.equals("range150")) {
                final String P = "OpportunisticUnicastRouter.";
                String t246a = P + "copiesNormal = 2", t246b = P + "copiesHigh = 4", t246c = P + "copiesCritical = 6";
                for (int rg : new int[]{150, 300, 600}) {
                    String b = "R" + rg + "_";
                    js.add(job150(exp, b + "single", s, false, rg));
                    js.add(job150(exp, b + "t246", s, false, rg, t246a, t246b, t246c));
                    js.add(job150(exp, b + "t246_cheat0.5", s, false, rg, t246a, t246b, t246c, "Urgency.cheaterShare = 0.5"));
                    js.add(job150(exp, b + "all6", s, false, rg, P + "copiesNormal = 6", P + "copiesHigh = 6", P + "copiesCritical = 6"));
                    js.add(job150(exp, b + "random", s, false, rg, P + "scoreMode = random"));
                    js.add(job150(exp, b + "FirstContact", s, false, rg, "Group.router = FirstContactRouter"));
                    js.add(job150(exp, b + "SprayAndWait", s, false, rg, "Group.router = SprayAndWaitRouter"));
                    js.add(job150(exp, b + "DirectDelivery", s, false, rg, "Group.router = DirectDeliveryRouter"));
                }
            } else if (exp.equals("flood150")) {
                final String P = "OpportunisticUnicastRouter.";
                String t246a = P + "copiesNormal = 2", t246b = P + "copiesHigh = 4", t246c = P + "copiesCritical = 6";
                for (int rg : new int[]{300, 600}) {
                    String b = "R" + rg + "_";
                    js.add(job150(exp, b + "single", s, true, rg));
                    js.add(job150(exp, b + "t246", s, true, rg, t246a, t246b, t246c));
                    js.add(job150(exp, b + "t246_cheat0.2", s, true, rg, t246a, t246b, t246c, "Urgency.cheaterShare = 0.2"));
                    js.add(job150(exp, b + "t246_cheat0.5", s, true, rg, t246a, t246b, t246c, "Urgency.cheaterShare = 0.5"));
                    js.add(job150(exp, b + "all4", s, true, rg, P + "copiesNormal = 4", P + "copiesHigh = 4", P + "copiesCritical = 4"));
                    js.add(job150(exp, b + "FirstContact", s, true, rg, "Group.router = FirstContactRouter"));
                }
            } else if (exp.equals("decay")) {
                // rapid battery decay: discovery draws P watts (phones lose P*400 J during the run)
                final String P = "OpportunisticUnicastRouter.";
                for (String pw : new String[]{"0.3", "10", "30", "100"}) {
                    for (String fm : new String[]{"none", "fixed", "lifetime"}) {
                        js.add(job150(exp, "P" + pw + "_" + fm + "_single", s, false, 300, "Group.scanEnergy = " + pw, P + "floorMode = " + fm));
                        js.add(job150(exp, "P" + pw + "_" + fm + "_t246", s, false, 300, "Group.scanEnergy = " + pw, P + "floorMode = " + fm,
                            P + "copiesNormal = 2", P + "copiesHigh = 4", P + "copiesCritical = 6"));
                    }
                }
            } else if (exp.equals("scale")) {
                final String P = "OpportunisticUnicastRouter.";
                Object[][] scen = {{"norm_x4_N96", Boolean.FALSE, 96}, {"flood_x4_N152", Boolean.TRUE, 152}, {"flood_x4_N96", Boolean.TRUE, 96}};
                for (Object[] sc : scen) {
                    boolean fl = ((Boolean) sc[1]).booleanValue();
                    int n = ((Integer) sc[2]).intValue();
                    js.add(job4(exp, sc[0] + "_single", s, fl, n));
                    js.add(job4(exp, sc[0] + "_t246", s, fl, n, P + "copiesNormal = 2", P + "copiesHigh = 4", P + "copiesCritical = 6"));
                    js.add(job4(exp, sc[0] + "_t246_cheat0.5", s, fl, n, P + "copiesNormal = 2", P + "copiesHigh = 4",
                        P + "copiesCritical = 6", "Urgency.cheaterShare = 0.5"));
                    js.add(job4(exp, sc[0] + "_FirstContact", s, fl, n, "Group.router = FirstContactRouter"));
                }
            } else if (exp.equals("anycast")) {
                // same as "scale" but a message counts as delivered at ANY rescue phone
                final String P = "OpportunisticUnicastRouter.";
                Object[][] scen = {{"norm_x4_N96", Boolean.FALSE, 96}, {"flood_x4_N152", Boolean.TRUE, 152}, {"flood_x4_N96", Boolean.TRUE, 96}};
                for (Object[] sc : scen) {
                    boolean fl = ((Boolean) sc[1]).booleanValue();
                    int n = ((Integer) sc[2]).intValue();
                    String any = "Group.anycastRescueFrom = " + n;
                    js.add(job4(exp, sc[0] + "_single", s, fl, n, any));
                    js.add(job4(exp, sc[0] + "_t246", s, fl, n, any, P + "copiesNormal = 2", P + "copiesHigh = 4", P + "copiesCritical = 6"));
                    js.add(job4(exp, sc[0] + "_t246_cheat0.5", s, fl, n, any, P + "copiesNormal = 2", P + "copiesHigh = 4",
                        P + "copiesCritical = 6", "Urgency.cheaterShare = 0.5"));
                    js.add(job4(exp, sc[0] + "_FirstContact", s, fl, n, any, "Group.router = FirstContactRouter"));
                }
            } else if (exp.equals("tiers")) {
                final String P = "OpportunisticUnicastRouter.";
                // name, copies for normal/high/critical, cheater share
                String[][] cfg = {{"single", "1", "1", "1", "0"}, {"t124", "1", "2", "4", "0"}, {"t246", "2", "4", "6", "0"},
                    {"t148", "1", "4", "8", "0"}, {"t468", "4", "6", "8", "0"}, {"all6", "6", "6", "6", "0"},
                    {"t246_cheat0.5", "2", "4", "6", "0.5"}, {"t468_cheat0.5", "4", "6", "8", "0.5"}};
                Object[][] scen = {{"norm_N24", Boolean.FALSE, 24}, {"flood_N38", Boolean.TRUE, 38}, {"flood_N24", Boolean.TRUE, 24}};
                for (Object[] sc : scen) {
                    for (String[] c : cfg) {
                        js.add(job3(exp, sc[0] + "_" + c[0], s, ((Boolean) sc[1]).booleanValue(), ((Integer) sc[2]).intValue(),
                            P + "copiesNormal = " + c[1], P + "copiesHigh = " + c[2], P + "copiesCritical = " + c[3],
                            "Urgency.cheaterShare = " + c[4]));
                    }
                }
            } else if (exp.equals("congested")) {
                final String P = "OpportunisticUnicastRouter.";
                for (int n : new int[]{38, 24}) {
                    js.add(job3(exp, "N" + n + "_single", s, true, n));
                    js.add(job3(exp, "N" + n + "_tiered", s, true, n, P + "copiesHigh = 2", P + "copiesCritical = 4"));
                    js.add(job3(exp, "N" + n + "_tiered_cheat0.5", s, true, n, P + "copiesHigh = 2", P + "copiesCritical = 4",
                        "Urgency.cheaterShare = 0.5"));
                    js.add(job3(exp, "N" + n + "_all4", s, true, n, P + "copiesNormal = 4", P + "copiesHigh = 4", P + "copiesCritical = 4"));
                }
            } else if (exp.equals("morecopies")) {
                final String P = "OpportunisticUnicastRouter.";
                for (int n : new int[]{38, 24}) {
                    js.add(job3(exp, "N" + n + "_single", s, false, n));
                    for (int c : new int[]{2, 4, 6, 8}) {
                        js.add(job3(exp, "N" + n + "_all" + c, s, false, n, P + "copiesNormal = " + c,
                            P + "copiesHigh = " + c, P + "copiesCritical = " + c));
                    }
                }
            } else if (exp.equals("category")) {
                js.add(job3(exp, "off", s, true, 38, "OpportunisticUnicastRouter.priority = false"));
                for (String c : new String[]{"0", "0.2", "0.5"}) {
                    js.add(job3(exp, "on_cheat" + c, s, true, 38, "OpportunisticUnicastRouter.priority = true",
                        "Urgency.cheaterShare = " + c));
                }
            } else if (exp.equals("floor3")) {
                // battery-blind = ties broken at random; battery-aware = ties broken by higher battery
                for (String tb : new String[]{"blind", "aware"}) {
                    for (String fm : new String[]{"none", "fixed"}) {
                        js.add(job3(exp, tb + "_" + fm, s, false, 38, "OpportunisticUnicastRouter.floorMode = " + fm,
                            "OpportunisticUnicastRouter.randomTieBreak = " + tb.equals("blind")));
                    }
                }
            } else if (exp.equals("prioparts")) {
                String[][] cfg = {
                    {"off", "priority = false"},
                    {"order_evict_only", "priority = true", "urgentFloorFactor = 1"},
                    {"full", "priority = true"},
                    {"nofloor_off", "priority = false", "floorMode = none"},
                    {"nofloor_on", "priority = true", "floorMode = none"}};
                for (String[] c : cfg) {
                    List<String> ov = new ArrayList<String>(Arrays.asList("btInterface.transmitRange = 300", "Group.bufferSize = 2000"));
                    for (int i = 1; i < c.length; i++) ov.add("OpportunisticUnicastRouter." + c[i]);
                    js.add(job(exp, c[0], s, true, ov.toArray(new String[0])));
                }
            } else if (exp.equals("floor")) {
                for (String fm : new String[]{"none", "fixed", "lifetime"}) {
                    js.add(job(exp, "floor_" + fm, s, true, "btInterface.transmitRange = 300",
                        "Group.bufferSize = 5M", "OpportunisticUnicastRouter.floorMode = " + fm));
                }
            } else if (exp.equals("compare")) {
                String[][] routers = {{"ours", "OpportunisticUnicastRouter"}, {"FirstContact", "FirstContactRouter"},
                    {"SprayAndWait", "SprayAndWaitRouter"}, {"DirectDelivery", "DirectDeliveryRouter"}};
                for (String r : new String[]{"150", "300", "600"}) {
                    for (String[] rt : routers) {
                        js.add(job(exp, rt[0] + "_" + r + "m", s, false, "btInterface.transmitRange = " + r,
                            "Group.router = " + rt[1]));
                    }
                }
            } else {
                throw new RuntimeException("unknown experiment: " + exp);
            }
        }
        return js;
    }

    static Path report(Job j, String kind) {
        return root.resolve(OUT).resolve(j.name + "_" + kind + ".txt");
    }

    static void parse(Job j) throws Exception {
        Path ms = report(j, "MessageStatsReport"), pe = report(j, "PriorityEnergyReport");
        if (!Files.exists(ms) || !Files.exists(pe)) return;
        for (String line : Files.readAllLines(ms, StandardCharsets.ISO_8859_1)) {
            String[] kv = line.split(":\\s*");
            if (kv.length == 2) put(j, kv[0].trim(), kv[1].trim());
        }
        for (String line : Files.readAllLines(pe, StandardCharsets.ISO_8859_1)) {
            if (line.startsWith("#")) continue;
            String[] t = line.trim().split("\\s+");
            if (t.length == 6 && (t[0].equals("normal") || t[0].equals("high") || t[0].equals("critical"))) {
                put(j, t[0] + "_created", t[1]);
                put(j, t[0] + "_prob", t[3]);
            } else if (t.length == 5 && t[0].equals("triage")) {
                put(j, "tri_" + t[1] + "_false", t[2]); put(j, "tri_" + t[1] + "_wait", t[3]); put(j, "tri_" + t[1] + "_max", t[4]);
            } else if (t.length == 5 && t[0].equals("alerts")) {
                put(j, "alert_decl", t[1]); put(j, "alert_true", t[2]); put(j, "alertq_decl", t[3]); put(j, "alertq_true", t[4]);
                if (Double.parseDouble(t[1]) > 0) put(j, "alert_prec", "" + (Double.parseDouble(t[2]) / Double.parseDouble(t[1])));
                if (Double.parseDouble(t[3]) > 0) put(j, "alertq_prec", "" + (Double.parseDouble(t[4]) / Double.parseDouble(t[3])));
            } else if ((t.length == 6 || t.length == 8) && t[0].equals("energy")) {
                put(j, "phones", t[1]); put(j, "dead", t[2]); put(j, "mean_left_pct", t[3]);
                put(j, "min_left_pct", t[4]); put(j, "relays", t[5]);
                if (t.length == 8) { put(j, "max_relays", t[6]); put(j, "low_handoffs", t[7]); }
            }
        }
        j.ok = j.m.containsKey("delivery_prob");
    }

    static void put(Job j, String k, String v) {
        try { double d = Double.parseDouble(v); if (!Double.isNaN(d)) j.m.put(k, d); } catch (NumberFormatException e) { /* skip */ }
    }

    static void run(Job j) throws Exception {
        parse(j);
        if (j.ok) return; // already done
        Path dir = root.resolve(OUT).resolve("settings");
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("Scenario.name = ").append(j.name).append("\n");
        sb.append("Report.reportDir = ").append(OUT).append("/\n");
        sb.append("MovementModel.rngSeed = ").append(j.seed).append("\n");
        sb.append("Urgency.seed = ").append(j.seed).append("\n");
        for (String o : j.overrides) sb.append(o).append("\n");
        Path ov = dir.resolve(j.name + ".txt");
        Files.write(ov, sb.toString().getBytes(StandardCharsets.ISO_8859_1));

        List<String> cmd = new ArrayList<String>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-Xmx" + j.xmx + "M");
        cmd.add("-cp");
        cmd.add("lib/*" + File.pathSeparator + ".");
        cmd.add("core.DTNSim");
        cmd.add("-b"); cmd.add("1");
        cmd.addAll(j.files);
        cmd.add(OUT + "/settings/" + j.name + ".txt");
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile())
            .redirectErrorStream(true).redirectOutput(root.resolve(OUT).resolve("settings").resolve(j.name + ".log").toFile());
        Process p = pb.start();
        if (!p.waitFor(40, TimeUnit.MINUTES)) p.destroyForcibly();
        parse(j);
    }

    // ------------------------------------------------------------ summary

    static double[] stat(List<Job> js, String key) {
        double sum = 0, sq = 0; int n = 0;
        for (Job j : js) {
            Double v = j.m.get(key);
            if (v != null) { sum += v; sq += v * v; n++; }
        }
        if (n == 0) return new double[]{Double.NaN, Double.NaN, 0};
        double mean = sum / n;
        double sd = n > 1 ? Math.sqrt(Math.max(0, (sq - n * mean * mean) / (n - 1))) : 0;
        return new double[]{mean, sd, n};
    }

    static String f(double v, int d) { return Double.isNaN(v) ? "-" : String.format("%." + d + "f", v); }

    static String pm(List<Job> js, String key, double scale, int d) {
        double[] s = stat(js, key);
        return f(s[0] * scale, d) + "+-" + f(s[1] * scale, d);
    }

    static void paired(StringBuilder sb, Map<String, List<Job>> by, String onL, String offL, String title) {
        List<Job> on = by.get(onL), off = by.get(offL);
        if (on == null || off == null) return;
        StringBuilder line = new StringBuilder("  " + title + ":");
        for (String k : new String[]{"high_prob", "critical_prob", "normal_prob", "delivery_prob"}) {
            double sum = 0; int n = 0, wins = 0;
            for (Job a : on) for (Job b : off) {
                if (a.seed == b.seed && a.m.containsKey(k) && b.m.containsKey(k)) {
                    double d = 100 * (a.m.get(k) - b.m.get(k)); sum += d; n++; if (d > 0) wins++;
                }
            }
            line.append("  ").append(k.replace("_prob", "")).append(" ")
                .append(n > 0 ? String.format("%+.1f (wins %d/%d)", sum / n, wins, n) : "-");
        }
        sb.append(line).append("\n");
    }

    static void summarize(List<Job> all, List<String> exps) throws Exception {
        StringBuilder sb = new StringBuilder();
        StringBuilder csv = new StringBuilder("exp,label,seed,created,delivered,delivery_prob,overhead,latency_s,hops,"
            + "normal_prob,high_prob,critical_prob,dropped,dead,mean_left_pct,relays,max_relays,low_handoffs\n");
        for (Job j : all) {
            csv.append(j.exp).append(',').append(j.label).append(',').append(j.seed);
            for (String k : new String[]{"created", "delivered", "delivery_prob", "overhead_ratio", "latency_avg",
                "hopcount_avg", "normal_prob", "high_prob", "critical_prob", "dropped", "dead", "mean_left_pct", "relays", "max_relays", "low_handoffs"}) {
                Double v = j.m.get(k);
                csv.append(',').append(v == null ? "" : v.toString());
            }
            csv.append('\n');
        }
        Files.write(root.resolve(OUT).resolve("all_runs.csv"), csv.toString().getBytes(StandardCharsets.ISO_8859_1));

        for (String exp : exps) {
            Map<String, List<Job>> by = new LinkedHashMap<String, List<Job>>();
            int failed = 0;
            for (Job j : all) {
                if (!j.exp.equals(exp)) continue;
                if (!j.ok) { failed++; continue; }
                if (!by.containsKey(j.label)) by.put(j.label, new ArrayList<Job>());
                by.get(j.label).add(j);
            }
            sb.append("== ").append(exp).append(ANY ? " (anycast)" : "").append(failed > 0 ? "   (" + failed + " runs FAILED)" : "").append("\n");
            sb.append(String.format("%-24s %2s %-12s %-9s %-8s %-8s %-12s %-12s %-12s %-5s %-6s %-7s %-7s %-6s %-6s %-7s %-7s %-7s%n", "setting", "n",
                "deliv%", "overhead", "lat_s", "hops", "normal%", "high%", "critical%", "dead", "busy", "lowhand", "alerts", "prec%", "precQ%", "wFIFO", "wQuota", "falseH"));
            for (Map.Entry<String, List<Job>> e : by.entrySet()) {
                List<Job> js = e.getValue();
                sb.append(String.format("%-24s %2d %-12s %-9s %-8s %-8s %-12s %-12s %-12s %-5s %-6s %-7s %-7s %-6s %-6s %-7s %-7s %-7s%n", e.getKey(), js.size(),
                    pm(js, "delivery_prob", 100, 1), f(stat(js, "overhead_ratio")[0], 2), f(stat(js, "latency_avg")[0], 1),
                    f(stat(js, "hopcount_avg")[0], 2), pm(js, "normal_prob", 100, 1), pm(js, "high_prob", 100, 1),
                    pm(js, "critical_prob", 100, 1), f(stat(js, "dead")[0], 1),
                    f(stat(js, "max_relays")[0], 0), f(stat(js, "low_handoffs")[0], 1),
                    f(stat(js, "alert_decl")[0], 0), f(stat(js, "alert_prec")[0] * 100, 0), f(stat(js, "alertq_prec")[0] * 100, 0),
                    f(stat(js, "tri_fifo_wait")[0], 1), f(stat(js, "tri_quota_wait")[0], 1), f(stat(js, "tri_fifo_false")[0] / 60, 1)));
            }
            if (exp.equals("priority") || exp.equals("prioparts")) {
                sb.append("paired differences in percentage points (mean over layouts; wins = layouts where the first is higher)\n");
            }
            if (exp.equals("priority")) {
                for (String buf : new String[]{"1000", "2000", "4000"})
                    paired(sb, by, "buf" + buf + "_on", "buf" + buf + "_off", "buffer " + buf + " B, ON minus OFF");
            }
            if (exp.equals("copies")) {
                sb.append("paired differences in percentage points by TRUE urgency, versus a single copy (mean over layouts)\n");
                for (int n : new int[]{38, 24}) {
                    String b = "N" + n + "_";
                    paired(sb, by, b + "tiered", b + "single", "N=" + n + " tiered 1/2/4 copies, honest");
                    paired(sb, by, b + "tiered_cheat0.2", b + "single", "N=" + n + " tiered, 20% cheaters");
                    paired(sb, by, b + "tiered_cheat0.5", b + "single", "N=" + n + " tiered, 50% cheaters");
                    paired(sb, by, b + "all4", b + "single", "N=" + n + " everyone 4 copies");
                }
            }
            if (exp.equals("scale") || exp.equals("anycast")) {
                sb.append("paired differences in percentage points by TRUE urgency, 4x area (mean over layouts)\n");
                for (String sc : new String[]{"norm_x4_N96", "flood_x4_N152", "flood_x4_N96"}) {
                    paired(sb, by, sc + "_t246", sc + "_single", sc + " tiers 2/4/6 minus single");
                    paired(sb, by, sc + "_t246_cheat0.5", sc + "_t246", sc + " 50% cheaters minus honest");
                }
            }
            if (exp.equals("tiers")) {
                sb.append("paired differences in percentage points by TRUE urgency (mean over layouts)\n");
                for (String sc : new String[]{"norm_N24", "flood_N38", "flood_N24"}) {
                    String b = sc + "_";
                    paired(sb, by, b + "t124", b + "single", sc + " tiers 1/2/4 minus single");
                    paired(sb, by, b + "t246", b + "single", sc + " tiers 2/4/6 minus single");
                    paired(sb, by, b + "t148", b + "single", sc + " tiers 1/4/8 minus single");
                    paired(sb, by, b + "t468", b + "single", sc + " tiers 4/6/8 minus single");
                    paired(sb, by, b + "all6", b + "single", sc + " everyone 6 minus single");
                    paired(sb, by, b + "t246_cheat0.5", b + "t246", sc + " 2/4/6, 50% cheaters minus honest");
                    paired(sb, by, b + "t468_cheat0.5", b + "t468", sc + " 4/6/8, 50% cheaters minus honest");
                }
            }
            if (exp.equals("congested")) {
                sb.append("paired differences in percentage points by TRUE urgency, heavy traffic (mean over layouts)\n");
                for (int n : new int[]{38, 24}) {
                    String b = "N" + n + "_";
                    paired(sb, by, b + "tiered", b + "single", "N=" + n + " tiered minus single");
                    paired(sb, by, b + "tiered_cheat0.5", b + "single", "N=" + n + " tiered+50% cheaters minus single");
                    paired(sb, by, b + "tiered_cheat0.5", b + "tiered", "N=" + n + " cost of 50% cheaters (vs honest tiered)");
                    paired(sb, by, b + "all4", b + "single", "N=" + n + " everyone 4 copies minus single");
                }
            }
            if (exp.equals("category")) {
                sb.append("paired differences in percentage points by TRUE urgency (mean over layouts)\n");
                paired(sb, by, "on_cheat0", "off", "honest senders, priority ON minus OFF");
                paired(sb, by, "on_cheat0.2", "off", "20% cheaters, priority ON minus OFF");
                paired(sb, by, "on_cheat0.5", "off", "50% cheaters, priority ON minus OFF");
            }
            if (exp.equals("prioparts")) {
                paired(sb, by, "order_evict_only", "off", "order+evict only minus off");
                paired(sb, by, "full", "off", "full priority minus off");
                paired(sb, by, "nofloor_on", "nofloor_off", "no floor: ON minus OFF");
            }
            sb.append("\n");
        }
        Files.write(root.resolve(OUT).resolve("summary.txt"), sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        System.out.println(sb);
    }

    public static void main(String[] args) throws Exception {
        root = Paths.get(".").toAbsolutePath().normalize();
        if (!Files.exists(root.resolve("one.bat")) || !Files.exists(root.resolve(LOAD)) || !Files.exists(root.resolve(FLOOD3))) {
            System.out.println("Run this in the ONE folder after InstallV2 (needs one.bat and " + LOAD + ").");
            return;
        }
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        boolean quick = false;
        List<String> exps = new ArrayList<String>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("quick")) quick = true;
            else if (args[i].equals("-any")) ANY = true;
            else if (args[i].equals("-j")) threads = Integer.parseInt(args[++i]);
            else if (args[i].equals("all")) exps.addAll(Arrays.asList("range150", "flood150", "decay", "scale", "city", "anycast", "tiers", "congested", "morecopies", "copies", "density", "category", "floor3", "lambda", "lambdacheck", "priority", "prioparts", "floor", "compare"));
            else exps.add(args[i]);
        }
        if (exps.isEmpty() && ANY) exps.addAll(Arrays.asList("range150", "density", "lambda", "floor3", "decay", "category", "prioparts", "morecopies", "tiers", "flood150"));
        if (exps.isEmpty()) exps.addAll(Arrays.asList("range150", "flood150", "decay", "scale", "city"));
        Files.createDirectories(root.resolve(OUT));

        final List<Job> all = new ArrayList<Job>();
        for (String e : exps) all.addAll(build(e, 1, quick ? 2 : 10));
        if (ANY) {
            for (Iterator<Job> it = all.iterator(); it.hasNext();) {
                Job j = it.next();
                if (j.exp.equals("scale") || j.exp.equals("anycast") || j.exp.equals("city")) { it.remove(); continue; }
                j.overrides.add("Group.anycastRescueFrom = " + j.n);
                j.name = "any_" + j.name;
            }
            exps.removeAll(Arrays.asList("scale", "anycast", "city"));
        }
        System.out.println(all.size() + " runs" + (ANY ? " (ANYCAST delivery)" : "") + ", " + threads + " at a time. Finished runs are skipped.");

        ExecutorService ex = Executors.newFixedThreadPool(threads);
        final AtomicInteger done = new AtomicInteger();
        final int total = all.size();
        final long t0 = System.currentTimeMillis();
        for (final Job j : all) {
            ex.submit(new Runnable() {
                public void run() {
                    try { RunExperiments.run(j); } catch (Exception e) { System.out.println("error in " + j.name + ": " + e); }
                    int d = done.incrementAndGet();
                    if (d % 20 == 0 || d == total)
                        System.out.println("  " + d + "/" + total + " done, " + (System.currentTimeMillis() - t0) / 1000 + " s");
                }
            });
        }
        ex.shutdown();
        ex.awaitTermination(24, TimeUnit.HOURS);
        summarize(all, exps);
        System.out.println("Paste batch_out/summary.txt back to me.");
    }
}
