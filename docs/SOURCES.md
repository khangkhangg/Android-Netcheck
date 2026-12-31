# Data sources

The app downloads each list straight to the phone. It sends only a normal web request with the name "Netcheck" and the app version. All matching happens on the phone. Entry counts are from 27 December 2026.

| Source | Used for | Entries | License | Credit |
| --- | --- | --- | --- | --- |
| [DB-IP country Lite](https://db-ip.com/db/download/ip-to-country-lite) | Country of a server | 711,243 ranges | CC BY 4.0 | [IP Geolocation by DB-IP](https://db-ip.com) |
| [DB-IP ASN Lite](https://db-ip.com/db/download/ip-to-asn-lite) | Owner of a network | 489,858 ranges | CC BY 4.0 | [IP Geolocation by DB-IP](https://db-ip.com) |
| [FCC consumer complaints](https://opendata.fcc.gov/d/vakf-fz8e) | Spam numbers | About 1,300 numbers | US government work | Federal Communications Commission |
| [HaGeZi pro](https://gitlab.com/hagezi/mirror) | Ad and tracker servers | 239,274 domains | GPL-3.0 | HaGeZi |
| [hostsVN](https://github.com/bigdargon/hostsVN) | Ad servers in Vietnam | 1,757 domains | MIT | BigDargon |
| [AdGuard companies](https://github.com/AdguardTeam/companiesdb) | Company names of trackers | 5,126 domains | CC BY-SA 4.0 | AdGuard and WhoTracks.Me |
| [IzzyOnDroid libraries](https://gitlab.com/IzzyOnDroid/repo/-/tree/master/lib) | Trackers inside apps | 214 libraries | GPL-2.0 or later | IzzyOnDroid |
| [Echap stalkerware indicators](https://github.com/AssoEchap/stalkerware-indicators) | Spyware apps, files and servers | 5,928 indicators | CC BY 4.0 | Echap |
| [MVT indicators](https://github.com/mvt-project/mvt-indicators) | Government spyware | 5,339 indicators | MIT, [Amnesty files](https://github.com/AmnestyTech/investigations) CC BY 2.0 | MVT project and Amnesty International |
| [HaGeZi threat feed, medium](https://gitlab.com/hagezi/mirror) | Suspicious servers | 260,010 domains | GPL-3.0 | HaGeZi |
| [hostsVN threat](https://github.com/bigdargon/hostsVN) | Scam and malware sites in Vietnam, exact names only | 4,979 domains | MIT | BigDargon |
| [HaGeZi threat addresses](https://gitlab.com/hagezi/mirror) | Dangerous addresses, only asks | 38,723 addresses | GPL-3.0 | HaGeZi |
| [Spamhaus DROP](https://www.spamhaus.org/drop/terms/) | Networks run by criminals | 1,769 ranges | Free with credit | (c) The Spamhaus Project |
| [FTC complaints mirror](https://github.com/usacallerlookup/ftc-robocall-dataset) | US spam numbers with 3 or more complaints | About 5,000 numbers | CC0 | usacallerlookup, FTC |
| [Bundesnetzagentur measures](https://www.bundesnetzagentur.de/DE/Vportal/TK/Aerger/Aktuelles/Ma%C3%9Fnahmen/start_RM.html) | German numbers, last 6 months, warning only | About 1,200 numbers | CC BY-ND 4.0 | Bundesnetzagentur |
| [Turkish Spam Numbers](https://github.com/symbuzzer/Turkish-Spam-Numbers) | Warning only | 201 numbers | GPL-3.0 | symbuzzer |
| [SpamChile](https://github.com/racuna/SpamChile) | Warning only | About 650 numbers | GPL-2.0 | racuna |
| [AndroDR rules](https://github.com/android-sigma-rules/rules) | Spyware and malware apps, without Zimperium and abuse.ch rows | About 600 indicators | CC BY 4.0 | AndroDR |
| [ESET malware-ioc](https://github.com/eset/malware-ioc) | Android malware files, 18 folders | 179 files | BSD-2-Clause | ESET |
| [MALVORA](https://github.com/hregy/malvora) | Persian malware files | 202 files | CC BY 4.0 | hregy |
| [PRODAFT AntiDot](https://github.com/prodaft/malware-ioc) | Bank malware files | 328 files | MIT | PRODAFT |
| [LoanWatch](https://github.com/marshalwahlexyz1/-The-Cost-of-Convenience-Identifying-Analyzing-and-Mitigating-Predatory-Loan-Applications-on-Android) | Loan apps reported to a regulator | 115 apps | MIT | LoanWatch authors |
| [CERT Polska](https://cert.pl/en/warning-list/) | Scam sites, exact names only | 129,736 domains | Free for any use | CERT Polska |
| [Taiwan police](https://data.gov.tw/en/datasets/176455) | Scam sites, exact names only | 106,017 domains | Open Government Data License, Taiwan | Ministry of the Interior, Taiwan |
| [CERT-AGID](https://cert-agid.gov.it) | Malware seen in Italy | 32 files | CC BY 4.0 | CERT-AGID |
| [Lookout](https://github.com/lookout/threat-intelligence) | Government spyware | 68 files | Apache-2.0 | Lookout |
| [Volexity](https://github.com/volexity/threat-intel) | EvilBamboo spyware | 212 files | BSD-2-Clause | Volexity |
| [Cisco Talos](https://github.com/Cisco-Talos/IOCs) | Arid Viper spyware | 15 files | CC0 | Cisco Talos |

Sales calls: `+34400` in Spain (BOE-A-2026-8409) and `+421888` in Slovakia (286/2022) are reserved by law. French automated call ranges (Arcep 25-2215), overseas ones included, are only labelled.

The FCC site refuses phones in some countries, such as Vietnam. `.github/workflows/fcc.yml` copies the counts to the branch `data` once a day, and the app reads that copy first.

Spamhaus data is downloaded on the phone only, at most once a day unless the user taps update. No copy ships with the app.

## Extra ad servers

`EXTRA_ADS` in `Sources.kt` has 42 ad and tracking servers that HaGeZi pro and hostsVN missed. In December 2026, 88 websites in Vietnam and 79 in the US were opened in a phone-sized browser, and the servers of social networks were checked against public lists. Servers that also run logins, videos, consent questions or tapped links were left out, such as `www.googletagmanager.com`, `ad.doubleclick.net`, `connect.facebook.net` and `imasdk.googleapis.com`. It also has 9 betting sites and link shorteners that the banners on `guphim.cfd` open. The banners themselves come from `guphim.cfd`, so they still show.

## Smart engine

The engine uses no list and sends nothing. It gives points for warning signs, and asks from 60 points. No single sign is enough.

| Sign | Points |
| --- | --- |
| Its address is on the HaGeZi threat address list | 40 |
| Its name has a word such as `ads` or `tracking` | 35 |
| Its name looks made up, such as `8e15.com` | 30 |
| Large uploads while the screen is off | 30 |
| Contacted at regular times | 25 |
| It has no name | 20 |
| The app has other warning signs | 20 |
| In a country rated not free | 15 |
| Data without encryption | 10 |

`PROTECTED` in `Sources.kt` names sign-in, payment, bank and message services that it never asks about.

## Corrections made by the app

- 175.45.176.0/22 always counts as North Korea. APNIC assigns it to North Korea, but DB-IP marks half of it as Germany.
- Cloudflare addresses in the spyware lists are skipped, because many unrelated sites share them.
- Entries for connectivity checks, a few Google system hosts and the list sources are ignored, because blocking them would break the phone or the updates.
- "Not free" countries follow Freedom House 2025, plus Hong Kong and Macao.

## Left out

| Source | Reason |
| --- | --- |
| Exodus Privacy | The data is ODbL, but the [API terms](https://github.com/Exodus-Privacy/exodus/blob/v1/doc/api.md) require a key and give none to Android apps |
| FTC Do Not Call data | The site answered an honest app request with error 404 |
| abuse.ch | Exports without a key closed on 21 October 2026 |
| Maltrail | New license |
| FireHOL level 1 | Lists home network ranges |
| Citizen Lab, DuckDuckGo, Disconnect | Non-commercial licenses |
| Zimperium | No license, and may name victims |
| VirusTotal, Google Safe Browsing, Koodous | Need a key, or the terms do not fit |
| PhoneBlock | Every user needs an account, and the data license is unclear |
| Paraguay and Colombia lists | Mostly single, unchecked reports |
| Yet Another Call Blocker data, CallShield | Old data |
| Vietnam prefix lists | Block up to 10 million numbers without evidence. No open Vietnamese number list found |
| OISD, StevenBlack | Same job as HaGeZi |

## Code

- Tailscale 1.106.8, BSD-3-Clause, (c) Tailscale Inc and contributors. See [TAILSCALE.md](TAILSCALE.md).
- amneziawg-go 3.1.20261221, MIT. See [VPN.md](VPN.md).
- ZXing core 3.5.3, Apache-2.0
