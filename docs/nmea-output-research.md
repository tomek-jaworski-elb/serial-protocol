# NMEA / AIS output for PPU and ECDIS programs: research

> Status: research 2026-12-17, implemented 2026-12-17 (docs/nmea-output-plan.md). Owner decisions are in section 11. Based on commit `7aad135`.

Goal: republish the ships of lake Silm as a standard navigation signal, so that programs made for real ships understand
it. Required programs: **OpenCPN, qtVlm, SEAiq Pilot**. Wanted: SafePilot, Qastor.

Tags: **(secondary)** = not the text of the body that owns the standard. IEC and NMEA texts are paid; only their free
previews were read. **[unverified]** = not confirmed, do not build on it without a test.
OpenCPN lines refer to commit [`759a6c5`](https://github.com/OpenCPN/OpenCPN/tree/759a6c5e03b758c5024685817f09ea0424b24a0d),
which can be newer than release 5.14.2.

## 1. Summary

1. **Feasible with the data we have.** Position, speed and true heading are in the frame; course, rate of turn and time
   can be derived.
2. **`speed` is in full-scale knots, positions are in real metres.** The field is 4.89 times the speed measured from the
   positions, and the square root of 24 is 4.90. Sent unchanged, every prediction would be almost 5 times too long (5.2).
3. **`heading` is measured from true north (within about 4 degrees), not from the lake grid** (5.3).
4. **The lake grid is the Polish PUWG 1965 zone II grid (EPSG:2172), shifted and turned.** Inverting `EncChart.toLake()`
   is good to 0.6-1.9 m (5.1).
5. **First version:** per ship one TCP port where the application listens. It sends `RMC`, `HDT` and AIS `VDO` for that
   ship, and AIS `VDM` for the other five (section 9).
6. **The simulator does not follow finding 2.** It moves a ship 4.9 times too fast for its `speed`. Test with the
   recording of May 2024, or correct the simulator first (section 10).
7. **SEAiq Pilot and qtVlm are closed programs.** Their manuals do not settle everything; the tests in section 10 do.

## 2. Standards in force

| # | Standard | Edition | Role |
|---|---|---|---|
| 2.1 | NMEA 0183 | [4.30, December 2023](https://www.nmea.org/nmea-0183.html) | The text sentences (`$GPRMC...`) |
| 2.2 | IEC 61162-1 | [Ed. 6, April 2024](https://webstore.iec.ch/publication/72729) | The same sentences as an IEC standard; serial, 4800 bit/s by default |
| 2.3 | IEC 61162-2 | [Ed. 2, April 2024](https://cdn.standards.iteh.ai/samples/108135/66a817295ba14eb98cac51bf544ff613/IEC-61162-2-2024.pdf) | Fast serial: 38400 bit/s by default, V.11 (RS-422 class) |
| 2.4 | IEC 61162-450 | [Ed. 3, April 2024](https://assets.vde-verlag.de/iec-normen/preview-pdf/info_iec61162-450%7Bed3.0%7Db.pdf) | Sentences in UDP multicast on a ship's Ethernet |
| 2.5 | IEC 61162-460 | [Ed. 3, April 2024](https://webstore.iec.ch/publication/72732) (search snippet) | Safety and security on top of 450 |
| 2.6 | NMEA 2000 / IEC 61162-3 | [3.000](https://www.nmea.org/nmea-2000.html) | CAN bus, binary |
| 2.7 | AIS, ITU-R M.1371 | [M.1371-6, February 2026](https://www.itu.int/dms_pubrec/itu-r/rec/m/R-REC-M.1371-6-202602-I!!PDF-E.pdf) | Content of the AIS messages |
| 2.8 | MMSI, ITU-R M.585 | [M.585-10, April 2026](https://www.itu.int/dms_pubrec/itu-r/rec/m/R-REC-M.585-10-202604-I!!PDF-E.pdf) | Ship numbers |

**What a PPU really receives.** On a real ship it plugs into the *pilot plug* of the AIS transponder. That port sends
mainly `!AIVDO` (own ship) and `!AIVDM` (other ships), not `GGA`/`RMC`/`HDT`: those are inputs of the transponder
([IEC 61993-2:2001](https://law.resource.org/pub/us/cfr/ibr/inc/iec/iec.61993-2.2001.pdf), older edition, secondary copy).
A pilot who needs better data brings a GNSS receiver and a rate-of-turn sensor. No PPU was found that reads IEC 61162-450
or NMEA 2000 from the plug [unverified].

## 3. Physical connection

| # | Way | Facts |
|---|---|---|
| 3.1 | Serial | IEC 61162-2 is RS-422 at 38400 8N1. A PC needs an RS-422 adapter, not a plain RS-232 port. |
| 3.2 | Pilot plug | 9-pin AMP 206486; TX A = 1, TX B = 4, RX A = 5, RX B = 6, shield = 9 ([IMO SN/Circ.227, 3.2](https://wwwcdn.imo.org/localresources/en/OurWork/Safety/Documents/IMO%20Documents%20related%20to/SN1-Circ.227%2C%20as%20amended%20by%20SN.1-Circ.245%2C%20%2B%20Corr.1%20%2B%20Corr.2.pdf)). Voluntary guideline, gives no baud rate. Carriage in the US: [33 CFR 164.46(g)](https://www.law.cornell.edu/cfr/text/33/164.46). |
| 3.3 | Wi-Fi pilot plug | A dongle with its own network. No common port: TRENZ [10.10.10.100:8919 TCP](https://cdn.shopify.com/s/files/1/0508/3568/5557/files/TRENZ_Pilot_Plug_IP65_Manual.pdf), PilotTech [10.10.10.21:8888](https://help.fieldsystems.trimble.com/sps/receiver-setup-sps585-using-is-pilot-plug.htm). The PPU connects to the dongle. |
| 3.4 | TCP / UDP port | IANA registers [10110 tcp and udp for `nmea-0183`](https://www.iana.org/assignments/service-names-port-numbers/service-names-port-numbers.csv). 10111 **udp** belongs to OneNet. |
| 3.5 | IEC 61162-450 multicast | AIS on 239.192.0.2:60002, GNSS on 239.192.0.4:60004, heading on 239.192.0.3:60003; a datagram starts with `UdPbC` and a zero byte (secondary: [libNmeaMulticast](https://github.com/stevemcgf/libNmeaMulticast), [codekilo](https://github.com/codekilo/nmea0183-iec61121-450-server)). Not needed here. |

**TCP or UDP.** TCP with our server listening works like a Wi-Fi pilot plug and is the only transport documented in all
three required programs (section 6). UDP multicast and broadcast do not leave a container on a Docker bridge network,
which is how `docker-compose.yml` runs the application [unverified on the server].

## 4. Format

### 4.1 Sentence

```
$GPRMC,074306.87,A,5336.42430,N,01930.68260,E,2.25,82.0,270524,,,A*5D<CR><LF>
```

- `$` starts a normal sentence, `!` an AIS one. Then two letters of the talker, three of the type, then comma-separated
  fields. An empty field means "not available".
- Checksum: XOR of all characters between `$`/`!` and `*`, as two hex digits.
- At most 82 characters with `$`, CR and LF ([gpsd](https://gpsd.gitlab.io/gpsd/NMEA.html), secondary).
- Talkers: `GP` GPS, `GN` several satellite systems, `HE` gyro compass, `TI` turn indicator [unverified], `II` integrated
  instruments, `AI` AIS station of a ship (secondary).
- Rate: IEC 61162-1 expects no more than one message per second, 61162-2 up to one per 20 ms. Ours is one frame per
  1-2 s per ship.

### 4.2 NMEA 0183 sentences

Field lists: [gpsd](https://gpsd.gitlab.io/gpsd/NMEA.html) (secondary). The examples use 53.6000 N 19.5200 E and invented
values; `pynmea2` accepted all of them with a valid checksum (except `THS`, which it does not know).

| # | Type | Fields in order, with units | Example |
|---|---|---|---|
| 4.2.1 | `RMC` | UTC; status A valid / V not; lat; N/S; lon; E/W; speed (kn); course true (deg); date ddmmyy; variation (deg); E/W; mode; navigational status (since 4.1) | `$GPRMC,120000.00,A,5336.0000,N,01931.2000,E,0.6,45.0,171226,,,A,S*1F` |
| 4.2.2 | `GGA` | UTC; lat; N/S; lon; E/W; fix quality; satellites; HDOP; altitude; M; geoid separation; M; age of corrections (s); station id | `$GPGGA,120000.00,5336.0000,N,01931.2000,E,1,08,0.9,0.0,M,0.0,M,,*55` |
| 4.2.3 | `GLL` | lat; N/S; lon; E/W; UTC; status; mode | `$GPGLL,5336.0000,N,01931.2000,E,120000.00,A,A*61` |
| 4.2.4 | `VTG` | course true; T; course magnetic; M; speed; N (kn); speed; K (km/h); mode | `$GPVTG,45.0,T,,M,0.6,N,1.1,K,A*3A` |
| 4.2.5 | `HDT` | heading true (deg); T | `$HEHDT,47.0,T*1C` |
| 4.2.6 | `THS` | heading true (deg); mode A/E/M/S/V. Newer replacement of `HDT` | `$HETHS,47.0,A*1E` |
| 4.2.7 | `ROT` | rate of turn (deg/min, minus = to port); status | `$HEROT,-12.0,A*35` |
| 4.2.8 | `RSA` | starboard or single rudder (deg, minus = to port); status; port rudder; status | `$IIRSA,5.0,A,,V*7C` |
| 4.2.9 | `RPM` | S shaft / E engine; number; rev/min; pitch (%); status | `$IIRPM,S,1,350.0,,A*68` |
| 4.2.10 | `ZDA` | UTC; day; month; year; zone hours; zone minutes | `$GPZDA,120000.00,17,12,2026,00,00*66` |
| 4.2.11 | `DTM` | local datum; subcode; lat offset (min); N/S; lon offset (min); E/W; altitude offset (m); reference datum | `$GPDTM,W84,,0.0,N,0.0,E,0.0,W84*6F` |

- GGA fix quality: 0 none, 1 GPS, 2 DGPS, 3 PPS, 4 RTK fixed, 5 RTK float, 6 estimated, 7 manual, 8 simulation.
- Mode letter: A autonomous, D differential, E estimated, F RTK float, M manual, N not valid, P precise, R RTK fixed,
  S simulator. The **last** field of `RMC` is another list, where `S` means *safe*
  ([Furuno 1815](https://www.manualslib.com/manual/1234703/Furuno-1815.html?page=138), secondary).
- **A real sentence with mode `S` should also carry status `V`** (gpsd quoting IEC, secondary), so a strict receiver drops
  it. OpenCPN does (6.1). Data marked as simulated this way would not be displayed.

### 4.3 AIS sentence

`!AIVDM,<parts>,<part>,<sequence id>,<channel>,<payload>,<fill bits>*hh`. `VDM` is a received ship, `VDO` is the own
ship, the content is the same. The payload packs 6 bits into each character. Message 1 fits in one sentence, message 5
needs two.

**Message 1, position, 168 bits** (M.1371-6, Table 46):

| Bits | Field | Unit | Not available |
|---|---|---|---|
| 6 + 2 + 30 | type, repeat, MMSI | | |
| 4 | navigational status | 0 under way using engine, 1 at anchor, 5 moored | 15 |
| 8 | rate of turn | 4.733 x sqrt(deg/min), signed, up to 126 = 708 deg/min | -128 |
| 10 | speed over ground | 0.1 kn, no negative values | 1023 |
| 1 | position accuracy | 1 = 10 m or better | 0 |
| 28 + 27 | longitude, latitude | 1/10000 minute (0.185 m north, 0.11 m east), WGS84 | 181, 91 deg |
| 12 | course over ground | 0.1 deg | 3600 |
| 9 | true heading | 1 deg | 511 |
| 6 | second of the position | 0-59 | 60 |
| 2 + 3 + 1 + 19 | manoeuvre, spare, RAIM, radio state | send 0 | |

**Message 5, ship data, 424 bits** (M.1371-6, Table 50):

| Bits | Field | Unit | Not available |
|---|---|---|---|
| 6 + 2 + 30 + 2 | type, repeat, MMSI, AIS version | | |
| 30 | IMO number | | 0 |
| 42 + 120 | call sign, name | 7 and 20 characters | `@` |
| 8 | ship type | 37 pleasure craft, 70 cargo, 80 tanker, 99 other | 0 |
| 9 + 9 + 6 + 6 | distances from the antenna to bow, stern, port, starboard | whole metres | all 0 |
| 4 | position source | 1 GPS | 0 |
| 20 | ETA: month, day, hour, minute | | 0, 0, 24, 60 |
| 8 | draught | 0.1 m | 0 |
| 120 + 1 + 1 | destination, DTE, spare | 20 characters | `@`, 1 |

Examples (same invented ship; `pyais` 3.3.1 decodes them to the intended values):

```
!AIVDM,1,1,,A,12vg20@t061IFh0Nbq01hQN00000,0*79
!AIVDM,2,1,1,A,52vg20H00000m?33340lt@Dj1<PU23400000000U0p51240Ht0k0Bi@00000,0*7D
!AIVDM,2,2,1,A,00000000008,2*2D
```

On air a transponder sends message 1 every 10 s at our speeds (3 1/3 s in a turn) and message 5 every 6 minutes.

## 5. Our data: questions settled from the code and recordings

Sources: the description of the radio transmission written by the maker of the system
(`_opis_silm_PM_AIS_/Transmisja Silm.eml.txt` and the PDF inside the ZIP next to it), the recording of 2024-05-27
(`docs/docs/LGX95Z~8/log.log`: 739 valid frames, Warta under way), the recording of 2018-05-04 (`_opis_silm_PM_AIS_/`,
bytes above 127 are damaged) and `docs/LogTerminal.txt`.

### 5.1 Position

1. **The lake grid is known exactly.** The description gives the formula and constants used on the ships. They match PUWG
   1965 zone II (EPSG:2172): converted with PROJ, they reproduce `EncChart.toLake()`, including its turn (11.84 degrees
   against 11.85). The description does not name the grid; this is inferred from the match.
2. **The inverse of `toLake()` is good enough.** Against the PROJ result it is off by 0.6-1.1 m near the moorings and up to
   1.9 m at the south end. PROJ states 1.0 m for its own conversion, so neither can be called the better one from a desk.
3. **Use the inverse of `toLake()`**, because then a ship sits on the ENC in the PPU exactly as it does on `/chart`.
   With `a = north + 202.775`, `b = east - 174.188`, `D = 64853.775 * 109047.664 + 22880.728 * 13607.825`:

   ```
   lat = 53.607 + (64853.775 * a + 13607.825 * b) / D
   lon = 19.511 + (109047.664 * b - 22880.728 * a) / D
   ```

   `north` is `positionX` and `east` is `positionY`.
4. **Decimals:** 5 decimals of a minute in `RMC` (0.02 m; the telemetry has 0.01 m). AIS is fixed at 4 (0.185 m).
5. A GNSS receiver standing on a pontoon would settle the remaining 1-2 m.

### 5.2 Speed and the 1:24 scale

1. **`speed` is full-scale knots.** Warta, 43 overlapping windows of 3 s, all from one fast run of 42 s: field divided by speed from the positions = 4.89 (80% of the
   windows between 4.86 and 4.94). Blue Lady: 4.76 from 4 windows. Froude's law for a 1:24 model gives
   sqrt(24) = 4.899. Example: the field says 11.0 kn, the model moves at 2.23 kn.
2. **No choice gives both full-scale knots and correct predictions**, because time on a 1:24 model runs 4.9 times faster:

| Option | Sent | Result in the PPU |
|---|---|---|
| **A. Lake as it is** (recommended) | real position, `speed / sqrt(24)`, hull about 12 m | Chart, vectors, CPA, TCPA and hull agree. The speed reads 2.2 kn where the crew thinks 11 kn. |
| B. Full-scale speed | real position, `speed` | The speed reads 11 kn. Vectors are 4.9 times too long and TCPA is wrong. |
| C. Everything x 24 | position x 24, hull about 290 m | The lake ENC no longer fits, and the motion on screen is 54 kn. Useless without a chart made for it. |

3. Alarm limits have to be reduced by hand. OpenCPN warns at CPA 2 NM, more than the whole lake.
4. **Kołobrzeg is a 1:16 model** (the owner, 2026-12-30), so its divisor is sqrt(16) = 4; the others are 1:24. Not measured: in the
   recordings Kołobrzeg never moves. To check it, compare its `speed` with its positions during a run, as in item 1.

### 5.3 Heading

The lake grid's north points to 348.15 degrees true, so `true = grid - 11.85`. If `heading` were measured from the grid,
the course in the grid minus the heading would be 0; from true north it would be 11.85; from magnetic north about 18
[unverified declination].

| Measured | Course in grid minus heading |
|---|---|
| Warta under way, 2024, 35 windows of the same 42 s run, one direction | 7.6 |
| Cherry Lady under way, 2018, 20 windows | 9.2 |
| Dorchester Lady under way, 2018, 13 windows with scatter | 11.5 |
| Moored ships against the pontoons (`docs/enc-map-plan.md`) | 7.5 to 10.3 |

1. **The reference is true north, not the grid**, with a remaining error of up to about 4 degrees that differs between
   ships. Drift by wind and the mounting of each compass are both in that number; the recordings cannot separate them.
2. **Recommended: `true heading = heading + 9 - 11.85 = heading - 2.85`.** It is the correction `/chart` already uses
   (`ANGLE_CORRECTION = 9`), so both screens show the hull alike.
3. Course: `true course = course in grid - 11.85`.
4. Better: one correction per ship, measured along a pontoon with a known bearing.

### 5.4 `gpsQuality`

1. **It is the estimated position error in metres**: the description says "Dokladnosc GPS [m]" and names its source, the
   position quality of the Leica `LLQ` sentence. The values are 0.01-0.12, typically 0.02-0.03, and the positions of a
   moored ship scatter by 1 cm from second to second.
2. Lady Marie sends about 1.5 in the same field. Whether she is that inaccurate or uses another unit is unknown.
3. **Fix quality and HDOP cannot be calculated from it.** The Leica sentence also has the fix type and the number of
   satellites, but the radio frame does not carry them. Use it only for the AIS accuracy bit (1 when at most 10 m).

### 5.5 Time and loss of signal

1. The frame has no time. Use the server's UTC clock at the moment the frame arrives; the server needs NTP. The delay of
   the radio is not known [unverified].
2. **Send a position only when a new valid frame arrives, never repeat the last one.** The programs then notice the loss:
   OpenCPN drops the own ship after 10 s, qtVlm switches its source after 5 s, SEAiq has an own-ship data alarm.
3. AIS targets stay much longer: OpenCPN greys a silent one after 8 minutes and removes it after 10. Reduce that in its
   options.

### 5.6 Found on the way: rudder and engine look wrongly decoded

At rest the rudder byte is 119-135 and the engine byte is 100-101 (Warta: 4-6). That looks like an offset (middle near 128,
zero near 100), but `MessageCommon` reads both as signed numbers and divides the rudder by 10. The description says only
"degrees" and "%". **`RSA` and `RPM` should wait until this is settled**, and it may affect what the application shows
today.

## 6. What the programs accept

| # | | OpenCPN (source read) | qtVlm 6.1 ([manual](https://download.meltemus.com/qtvlm/qtVlm_documentation_en.pdf)) | SEAiq Pilot ([manual](https://doc.seaiq.com/SEAiq.pdf), [Wi-Fi](https://doc.seaiq.com/NMEA_WiFiHelp.html)) |
|---|---|---|---|---|
| 6.a | TCP, program connects to us | yes | yes | yes, default |
| 6.b | UDP to the program's port | yes | yes | yes |
| 6.c | UDP broadcast / multicast | yes / yes | not documented / yes | not documented |
| 6.d | Own position | `RMC`, `GGA`, `GLL`, `VDO` | `RMC`, `GGA`, `GLL`; `VDO` is a checkbox | `VDO`; others not listed [unverified] |
| 6.e | Heading | `HDT`, `THS`, `HDG`, `VDO` | `HDT`, then `HDG`/`HDM` | not listed; `VDO` carries it |
| 6.f | Own hull size | typed in by the user | typed in by the user | from `VDO` or typed in |
| 6.g | Other ships | `VDM` 1, 5 | `VDM` | `VDM` |
| 6.h | Hull of another ship to scale | option, off by default | option | from 6-8 mm on the screen |
| 6.i | Bad checksum | rejected | unknown | rejected |
| 6.j | Mode `S` / status `V` | **rejected** | unknown | unknown |
| 6.k | Curved prediction from rate of turn | no | not documented | yes, from data or from heading |

### 6.1 OpenCPN details that shape the signal

1. `RMC` with mode `S` or `N` is treated as invalid (`libs/nmea0183/src/rmc.cpp:124`).
2. `VDO` works only with the talker `AI` (`model/src/ais_decoder.cpp:2587`).
3. If `RMC` and `VDO` come over one connection, the first one is used and the other ignored
   (`model/src/comm_bridge.cpp:1351`). Both describe the same ship, so this does no harm, but **`RMC` should go first**:
   `VDO` has only 0.1 kn and whole degrees.
4. It ignores `ROT` and `ZDA`. Course is dropped at or below 0.05 kn.
5. An MMSI starting with 97 becomes a distress beacon (`ais_decoder.cpp:379`).
6. The heading line is 1 NM long by default, longer than the lake. Shorten it in the options.

### 6.2 SafePilot and Qastor

1. **SafePilot** supports only Trelleborg's own receivers ([App Store](https://apps.apple.com/app/id682376922)). No list of
   sentences or ports is public, so our signal will probably not work [unverified].
2. **Qastor** claims interfaces to "most devices outputting NMEA data strings" and AIS
   ([QPS](https://qps.nl/qastor/all-specifications/)). Details have to come from the maker.

### 6.3 Trial versions of SEAiq Pilot

The [App Store](https://apps.apple.com/us/app/seaiq-pilot/id595198842) version works fully for 7 days, then only shows
charts. The maker's site offers a [30-day trial on request](http://seaiq.com/enterprise.html) for Windows and macOS.

## 7. Several ships at once

1. NMEA 0183 position sentences carry no ship number, so one connection can describe only one own ship. AIS messages carry
   an MMSI, so any number of ships can share a connection.
2. **Recommended: one TCP port per ship.** By default 10111 (Warta) to 10116 (Lady Marie); each port has its own variable, `NMEA_OUTPUT_PORT_WARTA` and so on (plan, D2). On each port that
   ship is the own ship and the other five are AIS targets. The pilot chooses a ship by choosing a port; nothing has to be
   switched on the server. 10111 is registered only for UDP, we use TCP.
3. Alternatives: one port with one own ship set in the configuration; or all six as AIS targets and no own ship, which
   suits an instructor's overview but gives no pilot functions.
4. **MMSI:** M.585-10 reserves no test numbers for ships, so every number in the ship range could belong to somebody.
   Proposal: 200000001-200000006. Country code 200 is not in the list of assigned codes
   ([Wikipedia](https://en.wikipedia.org/wiki/Maritime_identification_digits), secondary; check the ITU table). Avoid
   261xxxxxx (Polish ships), 97x (distress), 98x and 99x (other devices).
5. **The signal must never reach an AIS transmitter or a public AIS service.** Transmitting on the AIS channels needs a
   licensed station with an assigned MMSI. Polish regulations were not studied.

## 8. `ModelTrackDTO` to sentence fields

| # | Output field | Source | Have it? |
|---|---|---|---|
| 8.1 | Latitude, longitude | `positionX` (north), `positionY` (east), formula 5.1 | direct |
| 8.2 | Speed over ground | `abs(speed) / sqrt(scale)`: 24, Kołobrzeg 16 | direct |
| 8.3 | True heading | `heading - 2.85`, normalised to 0-360 | direct |
| 8.4 | Position accuracy bit | `gpsQuality` at most 10 m | direct |
| 8.5 | Ship name, MMSI | `modelName` (1-6) | direct |
| 8.6 | Hull length and beam | `length` and `width` in `ship-hulls.yml` are metres of the model (11.8; Blue Lady 13.78 x 2.38, x 24 = 331 x 57 m) | direct |
| 8.7 | Course over ground | positions over 3 s, minus 11.85 | derived. Steps of 0.7-1.1 deg over 3 s, 2.2-2.7 over 1 s. Leave empty below about 0.1 kn: a ship at rest shows up to 0.06 kn of noise. |
| 8.8 | Rate of turn | change of `heading` over 5 s | derived. Noise of about 1 deg/min over 5 s, 6 over 1 s. |
| 8.9 | UTC date and time | server clock | derived |
| 8.10 | Navigational status | 0 "under way using engine" for all | constant |
| 8.11 | Antenna position in the hull | not in the data; assume the middle | missing |
| 8.12 | Fix quality, satellites, HDOP, altitude | only inside the ship's receiver | missing, so no `GGA` |
| 8.13 | Rudder, engine revolutions | `rudder`, `engine` | unclear, see 5.6 |
| 8.14 | Tugs, bow thruster | no standard sentence in the required programs | not sent |

## 9. Recommended first version

**Transport:** TCP, the application listens on 10111-10116, on by default (11.7). It only sends and ignores input.

**For every valid frame of the port's own ship**, in this order: `RMC`, `HDT`, `VDO` message 1.
**For every valid frame of another ship:** `VDM` message 1.
**With the first frame and then every 30 s:** message 5 of all six ships (`VDO` for the own ship, `VDM` for the others), because
a program that connects late would otherwise wait for the hull sizes.

`VDO` is in the set for SEAiq, `RMC` and `HDT` for qtVlm and for OpenCPN's precision. Real frame of Warta, 2024-05-27
07:43:06 UTC (position -200.09, 200.25, `speed` 11.0, `heading` 85.7), checked with `pynmea2` and `pyais`:

```
$GPRMC,074306.87,A,5336.42430,N,01930.68260,E,2.25,82.0,270524,,,A*5D
$GPHDT,82.9,T*06
!AIVDO,1,1,,A,12vg20@rhFQID>DNc9Tk=2V=P000,0*21
```

**Not in the first version:** `GGA`, `GLL`, `VTG`, `ZDA`, `DTM`, `ROT`, `RSA`, `RPM`, UDP, serial output, IEC 61162-450,
NMEA 2000. Add one when a program proves to need it.

**Place in the code:**

1. `FrameIngestService.ingest()`, after the `isCRCValid` check, next to the publication on `/json`. Both transports and the
   simulator pass there. Skip `modelName == -1`.
2. It must never delay ingest: a slow or dead client gets a short queue and is then disconnected.
3. A lifecycle bean like `UdpServer`, started only when enabled.
4. The inverse conversion belongs next to `EncChart.toLake()`, sharing its constants, with a round-trip test.
5. No library is needed: a checksum, two text sentences and two bit layouts.
6. `docker-compose.yml` has to publish the ports. They have no login; they show no more than `/chart`, which is public.

## 10. Test plan and risks

1. **Unit tests:** the Warta frame above against the expected sentences; AIS against the published samples of
   [gpsd](https://gitlab.com/gpsd/gpsd/-/raw/master/test/sample.aivdm).
2. **Replay of the May 2024 recording** with `simulator/`. Warta runs at 11 kn from 09:42:28 to 09:43:10 and must move along
   her own speed vector. Work on a copy: that log says `Received the following delimited message`, the simulator looks for
   `Received delimited message`.
3. **`simulator generate` is not suitable yet.** `ShipMotion.step()` moves the ship by the full `speed` in m/s, 4.9 times
   too far, and uses the heading as a grid direction, so course and heading differ by about 9 degrees in the PPU.
4. **OpenCPN:** add the folder with `chart.000`; add a network connection: TCP, the server's address, port 10111. Check the
   ship on the ENC against `/chart`, the hull direction, five AIS targets, loss of signal with the `silence` fault.
5. **qtVlm:** the same. Its raw-data window marks rejected sentences.
6. **SEAiq Pilot** (no device yet, 11.3): start with the full set, then `RMC` + `HDT` only, then `VDO` only, to learn what it needs.

| # | Risk | Answer |
|---|---|---|
| 10.1 | SEAiq or qtVlm needs something its manual does not say | Test early, before work on details |
| 10.2 | The crew is confused by 2 kn instead of 11 kn | Decision 11.1 |
| 10.3 | Heading off by up to 4 degrees, visible when mooring | Correction per ship (5.3) |
| 10.4 | Simulated frames look like real ones in the PPU, because mode `S` is rejected | Never enable the output together with the simulator during training |
| 10.5 | Somebody navigates a real ship by this signal, or it reaches a public AIS network | Closed network only; the setting turns it off (11.7) |
| 10.6 | Whole metres in AIS: a hull 1.8 m wide becomes 2 m | Accepted limit of the standard |

## 11. Owner decisions (2026-12-17)

| # | Question | Decision |
|---|---|---|
| 11.1 | Which speed should the PPU show? (5.2) | **A setting.** Default: real model speed (option A). It can be switched to full-scale speed (option B), with vectors 4.9 times too long and a wrong TCPA. The setting changes the speed in `RMC`, `VDO` and `VDM` together. |
| 11.2 | How does a pilot choose the own ship? (7) | One TCP port per ship, 10111-10116. |
| 11.3 | On which device will SEAiq Pilot be tested? (6.3) | None for now. The first version is checked in OpenCPN and qtVlm; SEAiq support stays **unconfirmed** until somebody runs it. `VDO` stays in the set for its sake. |
| 11.4 | Which heading correction? (5.3) | The one of `/chart`: `heading - 2.85` for every ship. |
| 11.7 | Is the output on by default? | Yes, `NMEA_OUTPUT_ENABLED=true`; `false` turns it off. |
| 11.8 | Are `length` and `width` in `ship-hulls.yml` the real sizes of the models in metres? | Yes. |
| 11.9 | Is the simulator corrected? (10, point 3) | No. Speed and course are tested only on the recording of May 2024. |
| 11.10 | Is it recorded who is connected? | Yes: every connection and its end, on the console and in `logs/nmea.log` (details in the plan). |

Implementation plan: [`nmea-output-plan.md`](nmea-output-plan.md).

Still open, none of them blocks the first version:

| # | Question | Until then |
|---|---|---|
| 11.5 | Where is the GPS antenna on each model? (8.11) | Middle of the hull as `/chart` draws it, `shift` from `ship-hulls.yml` included (owner, 2026-12-21) |
| 11.6 | Who can explain the rudder and engine bytes, and Lady Marie's `gpsQuality`? (5.4, 5.6) | `RSA` and `RPM` are not sent |

## 12. Not checked

- No program was installed or run; every statement about behaviour comes from source code or manuals.
- The paid texts of IEC 61162 and NMEA 0183, SOLAS, and Polish regulations.
- The heading of Blue Lady, Kolobrzeg and Lady Marie under way: no usable recording.
- The network of the server and whether a PPU can reach it.

### Results of the checks (nmea-output-plan.md, Task 8)

| Step | Date | Result |
|---|---|---|
| M1-M3 | 2026-12-17 | Passed with the built JAR in a container with MariaDB, fed by the recording: six ports opened, a client on Windows received 190 sentences, decoded by `pynmea2` and `pyais` |
| M4 | 2026-12-17 | `nmea.log` written; `/chart` not looked at in a browser |
| M5-M9 | 2026-12-17 | Passed in OpenCPN 5.14.2 on Windows, by the owner (plan, What was already checked) |
| M12 | 2026-12-17 | Passed with a test client, then in OpenCPN 5.14.2 |
| M13 | 2026-12-17 | Passed: `NMEA_OUTPUT_ENABLED=false`, no port open |
| M10, M11, M14 | | Open: qtVlm, SEAiq Pilot, the station |
