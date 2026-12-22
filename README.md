# SaabWisApp

Przeglądarka dokumentacji serwisowej Saab WIS i diagnostyki FaultTrace (DTC) dla Androida (offline, EN/PL).

## Obsługiwane profile i nazwy plików

Aplikacja przechowuje dane każdego modelu oddzielnie. Dla wybranego profilu importuj pliki według schematu:

- `wis{model}.db` — baza indeksów drzewa i wyszukiwarki (wymagana)
- `wis{model}_assets.zip` — archiwum procedur HTML i rysunków (wymagane)
- `wis{model}_ft.db` — baza FaultTrace / DTC (opcjonalna)

| Profil      | Etykieta | Identyfikator (`{model}`) | Pliki                                               |
| :---------- | :------- | :------------------------ | :-------------------------------------------------- |
| Saab 9-2X   | 9-2X     | `92x`                     | `wis92x.db`, `wis92x_assets.zip`, `wis92x_ft.db`    |
| Saab 9-3 OG | 9-3 OG   | `93og`                    | `wis93og.db`, `wis93og_assets.zip`, `wis93og_ft.db` |
| Saab 9-3 NG | 9-3 NG   | `93ng`                    | `wis93ng.db`, `wis93ng_assets.zip`, `wis93ng_ft.db` |
| Saab 9-4X   | 9-4X     | `94x`                     | `wis94x.db`, `wis94x_assets.zip`, `wis94x_ft.db`    |
| Saab 9-5 OG | 9-5 OG   | `95og`                    | `wis95og.db`, `wis95og_assets.zip`, `wis95og_ft.db` |
| Saab 9-5 NG | 9-5 NG   | `95ng`                    | `wis95ng.db`, `wis95ng_assets.zip`, `wis95ng_ft.db` |
| Saab 900    | 900      | `900`                     | `wis900.db`, `wis900_assets.zip`, `wis900_ft.db`    |

Starsze pliki (`wis.db`, `wis_assets.zip`, `wis_ft.db`) oraz klucze preferencji (`selected_year`, `bookmarks`) są automatycznie mapowane na profil **9-3 NG (`93ng`)**.
