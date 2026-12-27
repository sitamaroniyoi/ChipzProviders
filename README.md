# ChipzProviders

Kumpulan ekstensi media untuk **ChipzStream** (Cloudstream). Setiap
ekstensi menyediakan katalog, halaman detail, dan pemutar video dari
sumbernya masing-masing, lengkap dengan subtitle bila sumbernya
menyediakan.

## Cara pasang

Di ChipzStream: Pengaturan -> Ekstensi -> Tambah repositori, masukkan:

```
https://raw.githubusercontent.com/sitamaroniyoi/ChipzProviders/main/repo.json
```

Repository ini juga sudah tertanam di ChipzStream mulai versi 1.4.4,
jadi tidak perlu ditambahkan manual lagi. Daftar ekstensi yang
tersedia tampil langsung di aplikasi setelah repository ditambahkan.

## Catatan teknis

- Ekstensi generik memakai penembus Cloudflare bawaan aplikasi dan
  penerjemah server video (daftar lengkapnya di `embed-watchlist.json`).
- `embed-watchlist.json` mencatat host embed yang dikenal, extractor-nya,
  ekstensi mana yang terpasang, dan ekstensi mana yang terbukti memakai
  host itu. Extractor host spesifik hanya dipasang ke ekstensi yang
  terbukti membutuhkannya; host yang belum terbukti cukup dicatat di
  watchlist, tidak disalin ke semua ekstensi.
- Commit dibuat per ekstensi; build dipicu sekali sesudahnya
  (workflow_dispatch) dan membuild ekstensi satu per satu, lalu
  menerbitkan hasilnya ke branch `builds`.
- Pesan commit dan log build memakai istilah teknis netral.
