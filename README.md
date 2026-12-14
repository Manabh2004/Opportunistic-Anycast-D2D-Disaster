
# Opportunistic D2D Routing for Post-Disaster Emergency Communication

*A Location-Unaware, Battery-Aware Multi-Hop Relaying Framework*

B.Tech Computer Science & Engineering, 7th Semester (2026-27)
Product Development Lab, Department of Computer Science & Engineering
Parala Maharaja Engineering College, Berhampur, Odisha (affiliated to BPUT)

## Team

| Name | Registration no. |
|---|---|
| Abhisek Panigrahy | 2301109097 |
| Asish Kumar Das | 2301109111 |
| Debasish Panda | 2301109122 |
| Manabh Chandra Prusty | 2301109136 |

## Mentors

- Dr. Niranjan Panigrahi
- Mr. Kisan Prayaga Patro

## About the project

After a disaster the cellular network may be down. In this project, survivors' phones pass short emergency messages to each other (device-to-device) until a message reaches any moving rescue-team phone. Rescue phones are recognised by a flag in their beacon, so no phone needs to know where the rescue team is.

Each phone uses only local information:

- A handover to any rescue phone in range is made first.
- Neighbours that already handled the message, have no buffer room, or are below a 5% battery floor are skipped.
- The remaining neighbours are ranked by contact probability, P = e^(-lambda * dt), which is based on how recently a phone handed a message to a rescue phone. Battery is the tie-break.
- The number of copies (2, 4 or 6) is set by the urgency of the message, and a sender gives up its copy only after an acknowledgment.

The router is implemented and evaluated in the [ONE simulator](https://akeranen.github.io/the-one/) (release 1.6.0).

### Main results (from the project report)

- With 150 phones and a 600 m radio range, the proposed router delivers 100% of messages with 0.9 extra transmissions per delivered message, against 1.7 for First Contact and 2.1 for random neighbour choice.
- At 300 m it delivers 92.2% with one copy and 99.0% with tiered copies 2/4/6, against 89.5% for First Contact.
- Over a 10 km x 10 km area for one simulated hour it delivers 93.3% with one copy and 98.1% with tiered copies, against 91.0% for First Contact.
- A battery floor, sending urgent messages first, a battery-aware tie-break and tuning lambda gave no measurable gain. These are reported as negative results.
- Cheating senders do little harm to delivery but overload the rescue team with false alerts.

## Requirements

- A JDK (Java 11 or newer; `java` must be able to run single-file programs).
- Stock **ONE 1.6.0** source: <https://github.com/akeranen/the-one/tree/v1.6.0>. This repository contains only our own files, not the simulator.

## Setup

1. Download and unpack ONE 1.6.0, and compile it once. The source has no compiled classes:

   ```
   compile.bat
   ```

   On Linux or macOS, run the `javac` commands inside `compile.bat` yourself.

2. Copy the files of this repository into the ONE folder, the one that contains `one.bat`:

   - `InstallV2.java`
   - `RunExperiments.java`
   - `custom_24s_1r_sweep_1km_r300.txt`
   - `gui_R600_t246_cheat0.5_random.txt`
   - `gui_R600_t246_cheat0.5_sweep.txt`

3. Install the router, report, movement model and settings files, and apply the simulator changes. Wait for `COMPILED OK`:

   ```
   java InstallV2.java
   ```

   `InstallV2.java` overwrites the files it generates every time it runs (see below), so put any permanent change into `InstallV2.java` itself.

## Running

Watch the final scenario (2 km x 2 km, 150 survivor phones, 3 rescue phones, 600 m) in the simulator window:

```
one.bat disaster_final.txt
```

Run it without a window (batch mode) and read the reports in `reports/`:

```
one.bat -b 1 disaster_final.txt
```

### Demonstration scenario

A small scenario with 24 stationary survivor phones and one rescue phone (drawn red) that sweeps a 1 km x 1 km area lane by lane at 3 to 6 m/s, with a 300 m radio range and no cheating senders:

```
mkdir gui_out
one.bat custom_24s_1r_sweep_1km_r300.txt
```

### Random versus sweep rescue movement

Heavy traffic, 150 phones, 600 m, tiers 2/4/6, 50% cheating senders. These files are layered on top of `disaster_v3.txt`:

```
one.bat disaster_v3.txt gui_R600_t246_cheat0.5_random.txt
one.bat disaster_v3.txt gui_R600_t246_cheat0.5_sweep.txt
```

Reports go to `gui_out/`. To run without a window, use `-b 1` as above.

### Experiments

```
java RunExperiments.java -any     main experiments, delivery to any rescue phone
java RunExperiments.java quick    2 layouts per setting, to test the setup
java RunExperiments.java all      every experiment (long)
java RunExperiments.java -j 2 all use 2 parallel runs (default: up to 4)
```

The summary is written to `batch_out/summary.txt` and the raw rows to `batch_out/all_runs.csv`. Runs that are already finished are skipped, so a run can be stopped and restarted. See the comment at the top of `RunExperiments.java` for the list of experiment names.

## Contents of this repository

| File | Purpose |
|---|---|
| `InstallV2.java` | Writes the router, report, movement model and settings files into the ONE folder and patches `ActiveRouter.java`, `EnergyModel.java`, `MessageRouter.java` and `NodeGraphic.java` |
| `RunExperiments.java` | Runs the experiments and writes the summary |
| `custom_24s_1r_sweep_1km_r300.txt` | Demonstration scenario (standalone) |
| `gui_R600_t246_cheat0.5_random.txt`, `gui_R600_t246_cheat0.5_sweep.txt` | Random versus sweep rescue movement |

### Files generated by `InstallV2.java`

| File | Purpose |
|---|---|
| `routing/OpportunisticUnicastRouter.java` | The proposed router |
| `routing/UrgencyTag.java` | Message urgency (normal, high, critical) from the tap-to-send categories, and the cheating-sender model |
| `report/PriorityEnergyReport.java` | Report with delivery by urgency, false alerts and energy |
| `movement/SweepMovement.java` | Lane-by-lane sweep movement for rescue phones |
| `disaster_v2.txt`, `disaster_v2_load.txt`, `disaster_v3.txt`, `disaster_v3_flood.txt`, `disaster_final.txt` | Scenario settings |

The patches to `EnergyModel.java` and `ActiveRouter.java` charge the battery per completed message handoff for every router, and the patches to `ActiveRouter.java` and `MessageRouter.java` add an optional delivery to any rescue phone (`Group.anycastRescueFrom`). The patch to `NodeGraphic.java` only changes the display: rescue phones are drawn as red dots. The original files are saved with the extension `.orig`.

## Reference

A. Keränen, J. Ott and T. Kärkkäinen, "The ONE Simulator for DTN Protocol Evaluation," SIMUTools, 2009.
