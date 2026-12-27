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

## Catatan

- Provider generik memakai penembus Cloudflare bawaan aplikasi dan
  penerjemah server video (StreamTape, Turbovid, FC2Stream, Luminscdn).
- Setiap push ke branch `main` otomatis membuild semua provider dan
  menerbitkan hasilnya ke branch `builds`.
