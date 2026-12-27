# ChipzProviders

Repository provider resmi untuk **ChipzStream** (Cloudstream). Semua provider
di sini bertipe NSFW dan ditujukan untuk profil YTTA.

## Cara pasang

Di ChipzStream: Pengaturan -> Ekstensi -> Tambah repositori, masukkan:

```
https://raw.githubusercontent.com/sitamaroniyoi/ChipzProviders/main/repo.json
```

Repository ini juga sudah tertanam di ChipzStream mulai versi 1.4.4,
jadi tidak perlu ditambahkan manual lagi.

## Daftar provider

| Provider | Situs | Keterangan |
|---|---|---|
| FreePornVideos | https://freepornvideos.xxx | Video dewasa dari freepornvideos.xxx |
| FullPorner | https://fullporner.com | Video dewasa full length |
| HDPorn92 | https://hdporn92.com | Video dewasa premium |
| JavHey | https://javhey.com | JAV subtitle Indonesia |
| JavSubId | https://javsubid.sx | JAV subtitle Indonesia |
| JavSubIndo | https://javsubindo.cc | JAV subtitle Indonesia manual, update harian |
| Javtiful | https://javtiful.com | JAV dari javtiful.com |
| LtxJav | https://ltxjav.com | JAV dari ltxjav.com |
| Roshy | https://roshy.tv | JAV decensored subtitle Inggris |
| SubindoJav | https://subindojav.com | JAV subtitle Indonesia |
| Sukawibu | https://sukawibu.com | JAV uncensored subtitle Indonesia |
| SupJav | https://supjav.com | JAV censored/uncensored, subtitle Inggris & Mandarin |
| MissAV | https://missav.ws | JAV censored/uncensored, FC2, Madou |
| JavHana | https://javhana.com | JAV LTX decensored, uncensored leak |
| JavMost | https://www.javmost.ws | JAV censored/uncensored |
| JavHDPorn | https://www.javhdporn.net | JAV uncensored/decensored, FC2 |

## Catatan

- Provider generik memakai penembus Cloudflare bawaan aplikasi dan
  penerjemah server video (daftar lengkapnya di `embed-watchlist.json`).
- `embed-watchlist.json` mencatat host embed yang dikenal, extractor-nya,
  provider mana yang terpasang, dan provider mana yang terbukti memakai
  host itu. Extractor host spesifik hanya dipasang ke provider yang
  terbukti membutuhkannya; host yang belum terbukti cukup dicatat di
  watchlist, tidak disalin ke semua provider.
- Commit dibuat per provider; build dipicu sekali sesudahnya
  (workflow_dispatch) dan membuild provider satu per satu, lalu
  menerbitkan hasilnya ke branch `builds`.
