# Prisma: catatan serah terima

Dokumen ini untuk agen atau pengembang yang melanjutkan proyek. Baca ini dulu, lalu `README.md`.

## Apa ini

Prisma adalah browser multi-profil untuk Android, pengganti ContainerBrowser yang berat dan penuh SDK iklan. Kode sumbernya ada di https://github.com/BeforeCT/PRISMA. Tiap profil punya cookie, storage, proxy, bookmark, dan mode desktop sendiri. Versi sekarang 0.13.0 (`versionCode 21`), APK arm64 sekitar 1,67 MB.

Permintaan pemilik proyek sejauh ini, semuanya sudah dikerjakan:

1. Proxy per profil, semua format umum, dengan atau tanpa sandi, bisa dinyalakan dan dimatikan.
2. Editor cookie seperti ekstensi Cookie-Editor, dengan pengambilan cookie per situs.
3. Lancar dengan 1000+ profil.
4. Inti jaringan ditulis dengan Rust.
5. Ekspor dan impor untuk pindah perangkat tanpa kehilangan sesi.
6. Antarmuka bergaya Cupertino, terang dan gelap, tetap kecil.
7. Banyak tab per profil.
8. Bookmark.
9. Nama dan ikon baru.
10. Mode desktop.
12. Buat massal dengan jumlah, tanpa proxy, dan halaman awal; uji tekan dan audit crash (0.7.0); snapshot dan layar cookie bertahap (0.7.1 sampai 0.7.3). Daftar uji di ponsel: `UJI-PONSEL.md`.
11. Unduhan berkas, dan "fitur penting lain": menu tahan-lama pada tautan, cari di halaman, video layar penuh, tab diingat, bagikan.

Pemilik berbahasa Indonesia. Balas dalam bahasa Indonesia.

## Batasan yang harus dijaga

- **Jangan ganti `applicationId` (`app.lite.container`) atau kunci tanda tangan rilis (`prisma.jks`).** ID paket itu peninggalan nama lama aplikasi; isinya tidak penting, tetapi harus tetap sama. Kalau salah satunya berubah, pembaruan tidak bisa dipasang di atas versi lama dan pengguna kehilangan semua profil. Lihat "Kunci tanda tangan" di bawah.
- **Jangan tambah dependensi runtime.** Satu-satunya adalah `androidx.webkit:webkit:1.12.1`. Tidak ada AppCompat, Material, Compose, atau pustaka JSON. Seluruh UI digambar sendiri di `Ui.kt`. Ukuran APK adalah fitur.
- **Setiap perubahan skema basis data butuh migrasi** di `Db.onUpgrade`, dan uji `oldDatabaseGainsProxySwitchAndOldBackupDefaultsToOn` harus tetap lulus. Skema sekarang versi 5.
- **Format cadangan harus tetap bisa membaca berkas lama** (gzip polos dan `LCB1` dari 0.1, ZIP dan `LCB2` dari 0.3+).
- Naikkan `versionCode` di setiap rilis.

## Susunan kode

| Berkas | Isi |
| --- | --- |
| `core/src/parse.rs` | Pengurai string proxy (semua format) |
| `core/src/net.rs` | Penerus HTTP lokal ke proxy hulu HTTP/SOCKS4/SOCKS5, gagal tertutup (502) |
| `core/src/lib.rs` | Jembatan JNI |
| `core/tests/chain.rs` | Uji rantai proxy ujung ke ujung |
| `app/.../Core.kt` | Deklarasi JNI |
| `app/.../Db.kt` | SQLite: `profiles`, `hosts`, `jar`, `trash`, `bookmarks`; objek `Desktop` |
| `app/.../Cookies.kt` | `CookieEngine` (antarmuka ke WebView), `CookieStore`, `CookieText` (JSON Cookie-Editor, Netscape, header), `Sites` |
| `app/.../Backup.kt` | Ekspor, impor gabung, pemulihan penuh bertahap, enkripsi AES-GCM berbingkai |
| `app/.../Ui.kt` | Sistem desain: palet, tipografi, ikon vektor (`Glyph`), `Sheet`, sakelar |
| `app/.../MainActivity.kt` | Daftar profil, edit profil, cadangan |
| `app/.../BrowserActivity.kt` | Browser: tab, proxy, bookmark, mode desktop |
| `app/.../CookiesActivity.kt` | Layar cookie per situs |
| `app/.../Downloads.kt` | Unduhan lewat penerus profil, tautan `blob:` dan `data:`, penamaan berkas |
| `app/src/test/.../BackupTest.kt` | Cadangan, migrasi, bookmark, user agent desktop |
| `app/src/test/.../CookieFlowTest.kt` | Alur cookie lewat `CookieStore` dengan penyimpan cookie tiruan |
| `app/src/test/.../DownloadTest.kt` | Unduhan terhadap server dan proxy sungguhan di host |
| `app/src/test/.../StressTest.kt` | Uji tekan: 5000 profil lewat layar, fuzz inti Rust lewat JNI, klien nakal ke penerus, cadangan rusak, ketukan acak |
| `app/src/test/.../OldAndroidTest.kt` | Layar dan penyimpanan di Android 8, 9, dan 11 tiruan |
| `app/src/test/.../Monkey.kt` | Helper bersama untuk ketukan acak |
| `core/tests/fuzz.rs` | Fuzz pengurai proxy |
| `app/src/test/.../ScreensTest.kt` | Uji layar dan render PNG ke `app/build/shots/` |
| `tools/` | Server SOCKS5 uji dan skrip emulator (lihat "Yang sudah dicoba dan gagal") |
| `shots/` | Render layar dan ikon dari build terakhir |
| `dist/` | APK rilis terakhir |

## Keputusan desain dan alasannya

- **WebView sistem dengan multi-profil androidx (`p<id>`).** Isolasi cookie dan storage diberikan WebView. Membawa mesin browser sendiri akan menambah puluhan MB.
- **Penerus HTTP lokal di Rust, satu per profil yang terbuka.** WebView tidak bisa autentikasi SOCKS, jadi WebView diarahkan ke `127.0.0.1:<port>` dan Rust meneruskan ke proxy hulu.
- **Hanya satu profil hidup pada satu waktu.** Penggantian proxy WebView berlaku untuk seluruh proses. `owner` di `BrowserActivity.teardown()` mencegah activity yang terlambat dihancurkan menghapus proxy profil berikutnya.
- **Cadangan membawa berkas data WebView**, bukan cookie saja. Sesi banyak situs tersimpan di localStorage dan IndexedDB. Pemulihan penuh ditulis ke folder sementara lalu ditukar saat proses mulai (`App.onCreate` → `Backup.applyStaged`), supaya tidak menyentuh berkas yang sedang dibuka WebView.
- **AES-GCM berbingkai 64 KB**, karena GCM sekali jalan menahan seluruh berkas di memori.
- **`Sites.of` memakai heuristik**, bukan daftar public suffix, demi ukuran.
- **Cookie dibaca lewat `CookieManager.getCookieInfo`.** WebView menulis `domain=` untuk semua cookie: titik di depan berarti cookie domain, tanpa titik berarti host-only. Salah membaca ini adalah penyebab sesi hilang di 0.1.
- **`CookieEngine` dan `CookieSources.open`** ada supaya logika cookie dan layarnya bisa diuji tanpa WebView.
- **Mode desktop** = user agent Chrome desktop dengan versi WebView perangkat, client hints `mobile=false` bila didukung, dan viewport 1280 lewat JavaScript.
- **Bookmark dengan `pid = 0`** tampil di semua profil.
- **Unduhan diambil aplikasi sendiri** (`HttpURLConnection` ke penerus di `127.0.0.1`), bukan `DownloadManager`, karena `DownloadManager` berjalan di luar aplikasi dengan IP asli perangkat dan tanpa cookie profil. Pengalihan diikuti manual supaya tiap lompatan mendapat cookie situsnya. Tautan `blob:` hanya ada di dalam halaman, jadi halaman diminta menyerahkan byte-nya lewat jembatan JavaScript `PrismaDl`; setiap panggilan butuh token acak yang hanya diketahui aplikasi. Skrip `HOOK_JS` menyimpan beberapa blob terakhir karena banyak halaman mencabut tautan blob sebelum aplikasi sempat membacanya.
- **Tidak ada izin penyimpanan.** Android 10+ menulis ke `Download/Prisma` lewat MediaStore; Android 8 dan 9 menulis ke folder aplikasi di penyimpanan bersama dan membukanya lewat `FileProvider`.

## Ketahanan terhadap crash

Inti Rust dibangun dengan `panic = "abort"`, jadi panic apa pun di Rust mematikan seluruh aplikasi. Karena itu masukan pengguna ke Rust harus selalu berakhir sebagai `Err`, dan `core/tests/fuzz.rs` beserta `StressTest` menjaganya. `test.sh` juga membangun inti untuk mesin host dan memuatnya lewat JNI di `StressTest`; pustaka native hanya bisa dimuat di satu lingkungan Robolectric, jadi **hanya `StressTest` yang boleh menyentuh `Core`**.

Penjaga yang ada dan alasannya, supaya tidak dihapus tanpa sengaja:

- `Sheet.show()` dan `dismiss()` tidak melakukan apa-apa kalau activity sudah selesai. Pekerjaan latar (ekspor, impor) bisa selesai setelah layarnya hilang.
- `onRenderProcessGone` di `BrowserActivity` mengembalikan `true` dan membuang semua WebView profil. Tanpa itu Android mematikan aplikasi saat proses halaman WebView mati. Halaman yang mematikannya tiga kali dalam 30 detik tidak dimuat lagi.
- `onTrimMemory` melepas WebView tab latar saat memori sistem menipis.
- `BrowserActivity` ber-`launchMode="singleTop"`, `MainActivity.open` menahan ketukan ganda, dan `onResume` menutup profil yang sudah kehilangan rute proxy. Dua profil hidup bersamaan berarti salah satunya berjalan lewat rute yang salah.
- `Backup.applyStaged` memindahkan data lama ke samping dan mengembalikannya kalau pemulihan gagal; `App.onCreate` menangkap sisanya. Kegagalan di sini terulang di setiap pembukaan aplikasi.
- `Backup.stageRestore` menolak basis data dari versi skema yang lebih baru.
- `Db.jar` dibaca per potongan, dan panjang nama, proxy, user agent, halaman awal, bookmark, dan tab dibatasi. Satu baris yang dibaca lewat cursor tidak bisa melebihi kira-kira 2 MB.
- Alamat yang diteruskan lewat `Intent` atau papan klip dibatasi; halaman `data:` bisa berukuran megabyte.
- `parse::valid_host` membatasi karakter nama host proxy, dan penerus menolak baris permintaan berisi karakter kontrol.
- `CookieStore.snapshotSoon` (dipakai saat profil dijeda) membaca cookie per host dalam potongan waktu pendek di thread utama, karena daftar host tumbuh dengan setiap alamat yang dimuat halaman dan bisa mencapai ribuan. Siapa pun yang membaca `Db.jar` harus melakukannya di dalam `CookieStore.whenIdle { }`, yang menunggu potongan terakhir tanpa menahan layar (duplikat profil dan `runJob` sudah begitu). Layar cookie memakai jalur yang sama lewat `CookieSource.load` dan menampilkan "Memuat cookie…" selama pembacaan belum selesai.
- `CrashLog` menyimpan jejak crash Kotlin terakhir ke `files/last-crash.txt` dan menawarkannya untuk disalin pada pembukaan berikutnya. Crash di Rust atau di proses WebView tidak tercatat di sana.
- Tema dasar di `values/` adalah `Theme.DeviceDefault.Light`; `DayNight` hanya ada sejak Android 10 dan dipakai lewat `values-v29/`.

`gradle :app:lintRelease` harus bebas galat sebelum rilis; pemeriksaan `NewApi`-nya menangkap pemanggilan yang tidak ada di Android 8.

## Mesin baru

Folder kerja pernah beberapa kali mundur ke keadaan lama atau berisi berkas rusak setelah mesin berganti. GitHub adalah satu-satunya sumber yang dipercaya; folder kerja hanya salinan. Di mesin baru:

```
GH_TOKEN=... sh tools/mesin.sh pulihkan    # atau clone repo lalu jalankan dari sana kalau tools/mesin.sh sendiri hilang
sh tools/mesin.sh alat
. $HOME/prisma-env.sh
sh test.sh
```

Yang tidak ada di GitHub dan tidak bisa dipulihkan dari sana: `prisma.jks` dan `keystore.properties`. `pulihkan` dan `periksa` memeriksa keduanya (SHA-256 `prisma.jks` harus `87d705d1…16ae50`). Kalau hilang, APK baru tidak bisa menimpa pemasangan yang ada; pemilik harus menyimpan salinannya di luar workspace.

## Perubahan 0.18.0

- **Tab baru dengan pilihan.** `BrowserActivity.newTabSheet()` dipanggil dari "Tab baru" di menu titik tiga dan di lembar tab. `Web.newTabChoices(home, bookmarks)` menyusun daftarnya: Halaman awal, lalu paling banyak 40 bookmark profil yang alamatnya `Web.loadable`. Daftar kosong berarti tidak ada bookmark, dan halaman awal langsung dibuka tanpa lembar.
- **User agent acak** (skema 12, kolom `profiles.ua_rand`). `RandomUa.of(fpSeed, uaWebView)` mengganti bagian `(Linux; Android …; MODEL Build/…)` dari user agent WebView ponsel dengan salah satu dari 20 ponsel di `RandomUa.DEVICES`, dipilih dari SHA-256 atas `fp_seed`; tanda `wv` dan versi Chrome dibiarkan. Urutan di `applyDesktop`: mode desktop, lalu UA acak, lalu UA ketikan pengguna. Bila WebView mendukung `USER_AGENT_METADATA`, model dan versi platform di client hints ikut disamakan. Yang tidak diubah dan bisa membantah UA: ukuran layar, `navigator.platform`, GPU WebGL, font. Daftar ponsel akan menua; perbarui sesekali.
- **Uji yang kadang macet, penyebabnya ditemukan.** `OldAndroidTest.randomPressesOnEveryScreen` sesekali tidak pernah selesai (di host tiga dari tujuh putaran; ini juga penjelasan paling masuk akal untuk CI 0.15.0 yang macet 60 menit). Jejaknya: di Android 8 (API 26) sorotan baris yang ditekan (ripple) dianimasikan oleh `AnimatorSet` berisi `ObjectAnimator` "opacity" 480 ms yang memegang sasarannya secara lemah. Bila dialognya ditutup di tengah animasi dan pengumpul sampah mengambil sasaran itu, `ObjectAnimator` berhenti tetapi `AnimatorSet`-nya tidak pernah selesai dan terus meminta bingkai, sehingga `idle()` Robolectric berputar selamanya. Ini kode Android, bukan kode Prisma, dan bergantung pada waktu pengumpul sampah. `Monkey.settle` kini menahan sasaran animasi selama uji dan menghentikan kelompok yang sudah kehilangan sasaran; setelah itu enam dari enam putaran selesai. `Monkey.watch` menulis `app/build/monkey-anim.log` bila `idle()` tidak kembali dalam satu menit, dan `app/build/monkey.log` mencatat setiap tekanan, jadi macet berikutnya bisa dijelaskan dari berkasnya. Apakah hal yang sama terjadi di ponsel Android 8 sungguhan tidak diketahui.
- Langkah migrasi 12 memeriksa dulu apakah kolomnya sudah ada (`PRAGMA table_info`), jadi aman dijalankan ulang.

## Perubahan 0.17.0

Fitur ini mula-mula hidup di cabang `eksperimen` (pra-rilis `v0.17.0-eksperimen.1`, versionCode 28) atas permintaan pemilik, lalu pemilik meminta agar diunggah ke `main`; 0.17.0 (versionCode 29) adalah kode yang sama. Cabang `eksperimen` masih ada di GitHub dan tertinggal dari `main`. Alat cabang tetap tersedia: berkas `CABANG` di samping README (atau `PRISMA_BRANCH`) membuat `tools/mesin.sh` dan `tools/rilis.py` bekerja pada cabang itu dan menerbitkan pra-rilis; tanpa berkas itu semuanya ke `main`.

Bilah alamat browser mendapat tombol X ("Hapus alamat") di dalam kapsulnya, tampil hanya saat bilah itu terfokus dan berisi (`buildUi` di `BrowserActivity`).

Skema basis data kini 11 (tabel `totp`). Setelah 0.17.0 dipasang, versi 0.16.0 ke bawah tidak bisa dipasang menimpanya, dan pulihkan penuh dari cadangan 0.17.0 ditolak di versi lama.

**Kode 2FA per profil.** Permintaan: tombol proxy di bilah browser pindah ke titik tiga dan diganti penyimpan 2FA sekali-ketuk-salin, terpisah per profil, aman, ikut cadangan.

- `Totp.kt`: `Totp` (RFC 6238, Base32, baca kunci mentah atau tautan `otpauth://`) dan `Vault` (segel AES-GCM; kunci di Android Keystore beralias `prisma-2fa`, tidak bisa diekspor; id profil menjadi data tambahan yang ikut disegel, jadi baris yang dipindah ke profil lain tidak terbuka).
- `Db`: skema 11, tabel `totp(pid, label, sealed, digits, period, algo)`. Kunci polos tidak pernah ditulis ke basis data. Hapus profil ikut menghapus barisnya.
- `TwoFactor.kt`: lembar daftar dan lembar tambah, keduanya `FLAG_SECURE`. Kunci dibuka hanya selama lembar tampil dan dinolkan saat ditutup. Tidak ada jembatan JavaScript; WebView tidak pernah menerima kunci atau kode. Salin memakai `secretClip` dan dihapus setelah 60 detik bila label klip masih milik kita (di latar belakang Android tidak mengizinkan membaca papan klip, jadi di sana tidak dihapus).
- `BrowserActivity`: slot perisai menjadi `Glyph.Key`; `moreMenu` mendapat "Proxy: aktif/mati/tidak ada"; warna titik tiga oranye bila proxy profil dimatikan, supaya peringatan itu tetap terlihat.
- `Backup`: kunci keluar dari segelnya hanya di `codes()`, dan hanya untuk cadangan bersandi: per profil di `backup.json` (kunci `totp`, untuk tambah sebagai profil baru dan berkas satu profil) dan `totp.json` di dalam ZIP (dengan nomor profil, untuk pulihkan penuh). Saat impor, kunci disegel ulang dengan kunci ponsel itu (`addCodes`, `settleCodes`). Cadangan tanpa sandi hanya membawa salinan basis data yang barisnya tersegel: terbuka lagi di ponsel yang sama, tampil "Tidak bisa dibuka di perangkat ini" di ponsel lain.
- "Duplikat beserta cookie" tidak menyalin kunci 2FA.
- **Ekspor 2FA saja** (permintaan lanjutan: cadangan berisi 2FA saja, format `nama|kunci`, bisa dibuka tanpa Prisma, misalnya dengan ZArchiver). `ZipAes.kt` menulis dan membaca ZIP bersandi tata letak WinZip AE-2 (AES-256 mode counter little-endian, PBKDF2-HMAC-SHA1 1000 putaran, HMAC-SHA1 10 byte), ditulis sendiri karena `java.util.zip` tidak mendukungnya dan aplikasi tidak memakai pustaka tambahan. Isi tidak dimampatkan (metode Store). `Totp.export`/`parseLines` menangani baris teks; kunci dengan pengaturan tidak baku ditulis sebagai tautan `otpauth://` setelah `|`. Satu profil: lembar Kode 2FA → "Ekspor atau impor" (`TwoFactor.Files`, dipenuhi `BrowserActivity` dengan pemilih berkas sistem). Semua profil: Pengaturan → "Ekspor kode 2FA" (`TwoFactor.exportAll`), satu berkas teks per profil. Sandi wajib, minimal 8 karakter ASCII, tidak disimpan. Kelemahan yang disengaja demi bisa dibuka aplikasi lain: 1000 putaran PBKDF2 itu lemah terhadap tebak-tebakan sandi pendek, dan nama entri (nama profil) tidak tersandi. Ini jalur kedua tempat kunci keluar dari segelnya, selain `Backup.codes()`.

Yang tidak bisa diuji di host: Android Keystore yang sebenarnya (uji memakai kunci di memori sebagai pengganti), `FLAG_SECURE` terhadap screenshot sungguhan, dan perilaku papan klip Android. Kalau Keystore sebuah ponsel menolak, kunci tidak disimpan dan lembar tambah mengatakannya.

## Perubahan 0.16.0

Permintaan pemilik: ganti nama berkas dan pilih folder saat mengunduh, serta ubah halaman awal banyak profil sekaligus.

**Nama dan folder unduhan.** `BrowserActivity.confirmDownload` kini berisi kotak nama dan baris "Simpan ke". Nama yang diketik dibersihkan `Downloads.named` (karakter terlarang diganti, nama tanpa ekstensi memakai ekstensi saran). Hanya nama yang benar-benar diubah yang dipaksakan (`start(name = …)` → `fetch(keepName = true)`); kalau tidak diubah, nama dari jawaban server masih boleh menggantikan tebakan seperti dulu. Folder: `Downloads.tree(ctx)` di SharedPreferences `downloads` menyimpan alamat pohon dokumen hasil `ACTION_OPEN_DOCUMENT_TREE` (izin dipertahankan dengan `takePersistableUriPermission`); kosong berarti `Download/Prisma`. `publicTarget` meneruskan ke `treeTarget`, yang membuat berkas dengan `DocumentsContract.createDocument` bertipe `application/octet-stream` (supaya penyedia tidak menambah ekstensi kedua), dan menghapusnya bila unduhan gagal. Kalau folder tidak lagi bisa ditulis, unduhan gagal dengan pesan yang menyuruh memilih folder lagi; tidak ada pengalihan diam-diam ke folder lain. Izin folder lama tidak dilepas, karena bisa saja folder yang sama dipakai cadangan otomatis. Pilihan folder berlaku untuk semua profil dan tidak ikut cadangan.

Yang tidak bisa diuji di host: lembar unduhnya sendiri (layar browser berhenti di pemeriksaan WebView), pemilih folder sistem, dan apakah berkas di folder pilihan bisa dibuka dari lembar Unduhan (alamatnya alamat dokumen, bukan MediaStore). Jalur tulisnya diuji dengan penyedia dokumen tiruan di `DownloadTest`.

**Halaman awal massal.** `MainActivity.homeSheet(ids)` + `Db.setHomes`. Pintu masuk sama seperti Atur proxy: Massal (profil yang tampil), Aksi (profil yang dicentang), dan "Pilih profil sendiri". `pickingProxy` diganti `pickFor: PickFor?` (Proxy, Home) dengan bilah masing-masing. Kotak kosong berarti kembali ke bawaan dan meminta konfirmasi dulu.

## Perubahan 0.15.1

Permintaan pemilik: bisa memilih profil mana yang proxynya dipasang, diganti, atau dihapus. Lembar "Atur proxy" mendapat tautan **Pilih profil sendiri** (hanya saat tidak sedang memilih). Tautan itu menutup lembar dan memulai mode pilih dengan `pickingProxy = true`: bilah bawahnya `proxyPickBar` (Pilih semua, Atur proxy, Batal) menggantikan `pickBar`, jadi Hapus profil tidak ada di dekat jari. **Atur proxy** di bilah itu membuka `proxySheet(pickedInOrder())`, berjudul "Atur proxy N profil". `stopPicking` mengembalikan `pickingProxy` ke false. Daftar utama dipakai sebagai pemilih supaya pencarian, saringan, dan grup tetap berlaku untuk ribuan profil; tidak ada daftar centang kedua.

## Perubahan 0.15.0

Permintaan pemilik: pasang proxy massal ke profil lama yang tanpa proxy, ganti massal, dan hapus massal, dengan UI ringkas. Lembar "Ganti proxy" lama diganti satu lembar `MainActivity.proxySheet(ids)`: pemilih sasaran (Tanpa proxy / Ber-proxy / Semua, dihitung dari `Db.proxied()` terhadap `ids`), satu kotak daftar, **Pasang proxy** (`Bulk.spread` + `Db.setProxies`, sama seperti dulu) dan **Hapus proxy** (`setProxies` dengan proxy kosong, setelah konfirmasi). Sasaran awal "Tanpa proxy" bila ada, kalau tidak "Ber-proxy". Dua pintu masuk: bilah bawah **Massal** kini membuka menu dua pilihan (`bulkMenu`: Buat banyak profil, Atur proxy) dan memakai `db.ids(filter, show)`, yaitu profil yang sedang tampil; **Aksi** di mode pilih memakai profil yang dicentang. Tidak ada perubahan skema. Hapus proxy mengosongkan kolom `proxy` (bukan sekadar mematikan sakelar), jadi profil itu tersambung langsung; `setProxies` ikut mengosongkan zona waktu dan hasil cek.

## Perubahan 0.14.2

Laporan pemilik dari ponsel: unduhan `github-recovery-codes.txt` gagal dengan "server menjawab 404". WebView hanya memberi tahu alamat berkas lewat `DownloadListener`, lalu `Downloads.fetch` memintanya ulang dengan GET dari luar halaman, dan GitHub menolaknya. Alasan persis penolakan belum dipastikan (butuh akun): tombolnya mengirim formulir POST, atau GitHub hanya melayani permintaan dari halamannya.

Perbaikan menutup keduanya. `Downloads.HOOK_JS` kini juga mengingat formulir POST terakhir yang dikirim halaman (`window.__prismaForm`: alamat, enctype, FormData; lewat peristiwa `submit` dan `form.submit()`). Di `BrowserActivity.confirmDownload`: kalau alamat unduhan sama dengan alamat formulir itu (`postedScript`), halaman langsung diminta mengambil berkasnya (`pageScript`: `fetch` dengan `credentials: 'include'`, POST dengan isi formulir yang sama) dan mengirimnya ke `Bridge` seperti unduhan blob. Kalau tidak, `Downloads.fetch` berjalan seperti biasa, dan bila situs menjawab 4xx unduhan yang sama diserahkan ke halaman (`onRefused` → `handOver`) sebelum dinyatakan gagal. Nama berkas tetap yang disetujui pengguna.

Akibat yang perlu diingat: formulir terkirim dua kali (sekali oleh WebView, sekali oleh `fetch`), berkas lewat jalur ini dimuat ke memori halaman dan dikirim per 384 KB lewat jembatan JS, dan `fetch` lintas-asal tanpa CORS tetap gagal. Skrip-skrip itu ditulis `DownloadTest` ke `app/build/js` dan dijalankan `tools/download_js_test.js` di Node, jadi yang diuji adalah teks persis buatan Kotlin. Apakah ini benar-benar menyelesaikan kasus GitHub baru terbukti setelah dicoba di ponsel.

## Perubahan 0.14.1

Hanya tata letak layar daftar profil, atas permintaan pemilik. Bilah bawah menjadi empat tombol: Baru, Massal, Cek proxy, Pengaturan (`Glyph.Gear`). Ekspor, Impor, Cadangan otomatis, Penyimpanan, dan Kelola grup pindah ke lembar `MainActivity.settings()`. Kepala layar tinggal judul, jumlah profil, dan tombol pilih banyak; tombol "+" dan titik tiga di sana dihapus karena isinya sudah ada di bilah bawah. Lembar perantara "Ekspor" (Ekspor sekarang / Cadangan otomatis) dihapus. Dua ikon urut dan saring di samping kolom cari digabung menjadi satu tombol ("Urut dan saring") dengan satu menu `viewMenu` berisi bagian Urutkan, Tampilkan, dan Grup; menunya bergulir kalau lebih tinggi dari ruang di bawah tombol. Tidak ada perubahan perilaku, skema, atau format berkas. Uji yang mengetuk "Ekspor" di layar utama kini lewat "Pengaturan".

## Perubahan 0.14.0

Tiga hal: daftar profil dirapikan, pemakaian penyimpanan dibatasi, dan temuan audit keamanan atas 0.13.0 (`sources/prisma-security-audit-0.13.md` di workspace, S-01 sampai S-25) diperbaiki. Skema basis data tetap 10.

**Tampilan.** Baris chip urut/tampil/grup di bawah kolom cari diganti dua tombol ikon di samping kolom cari (`Glyph.Sort`, `Glyph.Filter`) yang membuka `Dropdown` (PopupWindow, di `Ui.kt`). Saringan aktif tampil sebagai label yang bisa dilepas; baris label itu tidak ada selama tidak ada saringan. "Lainnya" di kepala layar membuka menu berisi Penyimpanan, Cadangan otomatis, dan Kelola grup. Urutan baru `Show.Sort.Newest`. `onPause` menutup dropdown yang terbuka.

**Penyimpanan** (`Storage.kt`). Yang besar adalah cache halaman WebView per profil. `Storage.atStart` (dipanggil di `App.onCreate`, sebelum WebView dimuat) menghapus cache profil yang paling lama tidak disentuh sampai jumlahnya di bawah batas (bawaan 300 MB). Pembersihan manual hanya menaruh tanda lalu membuka ulang aplikasi, karena cache tidak boleh dihapus selagi WebView hidup. `Storage.settle()` dipanggil sebelum WebView pertama dibuat supaya pembersihan selesai dulu. Tata letak direktori WebView di ponsel belum pernah dilihat, jadi kodenya tidak bergantung pada nama direktori profil: ia mencari direktori cache di mana pun letaknya. Berkas basis data tidak perlu dipadatkan: SQLite Android mengembalikan ruang sendiri setelah baris dihapus (uji `storageIsMeasuredAndKeptUnderACeiling` menjaganya).

**Zona waktu ikut IP.** Sakelar "Zona waktu ikut proxy" berganti nama dan kini berlaku di profil tanpa proxy: `BrowserActivity.findZone` menanyakan lokasi lewat sambungan langsung (jadi lewat VPN kalau ada) setiap profil dibuka dan tidak menyimpannya, karena server VPN bisa berganti.

**Perbaikan audit.**

- S-01, S-09, S-25, S-16 (inti Rust): `start_on` memasang penerus di alamat loopback acak yang dipilih `Native.host` sekali per proses; kepala permintaan dibatasi 30 detik; paling banyak 512 klien per penerus; kepala dengan CR atau LF tunggal ditolak; teks galat tidak menyebut Prisma. Autentikasi dengan token (saran audit) tidak dipakai karena perilaku WebView terhadap jawaban 407 dari proxy belum pernah dilihat di ponsel.
- S-02, S-20: `Native.start` menolak teks yang berarti "tanpa proxy" (`direct`, `none`), sehingga profil tidak pernah mendapat penerus tanpa proxy di belakangnya. `Backup.importedProxy` menormalkan proxy dari berkas impor. `Bulk.plan` menganggap baris seperti itu tidak valid. `maskProxy` juga menutup sandi pada bentuk `user:pass@host:port` dan `host:port:user:pass`.
- S-03: `teardown` menghentikan penerus seketika tetapi baru mencabut rute proxy WebView 1,5 detik kemudian, dan hanya kalau belum ada profil lain yang mengambil alih. Permintaan yang masih berjalan saat profil ditutup gagal di penerus yang sudah mati, tidak keluar langsung. Belum dibuktikan di ponsel.
- S-18: `removeImplicitRules()`, jadi alamat loopback dan jaringan lokal ikut lewat proxy.
- S-05 (`guard.js`): skrip hanya dijalankan di dalam bingkai kalau fungsi bawaan bingkai itu masih asli (`pristine`); kalau tidak, bingkai dipasangi dari jendela induk. `Range.insertNode`, `Range.surroundContents`, dan bingkai di dalam shadow tree kini tercakup. Shadow tree yang ditulis di markup halaman (`<template shadowrootmode>`) belum.
- S-06, S-07, S-08: `stageRestore` menolak basis data yang gagal `quick_check`, punya trigger atau view, atau tidak punya tabel profil; direktori service worker tidak diambil; jumlah byte dibatasi ruang kosong perangkat dikurangi 200 MB; daftar profil dibatasi 1 GB teks dan 20.000 profil; berkas format 0.1 dibatasi 64 MB. `CookieStore.applyPending` menahan JSON rusak. `deleteStored` tidak berhenti karena satu nama yang gagal.
- S-10: nama berkas unduhan `blob:` ditanyakan ke halaman sebelum lembar konfirmasi tampil, dan nama yang dikirim halaman sesudahnya diabaikan. Halaman yang mengirim lebih dari ukuran yang dinyatakannya diputus.
- S-11, S-13: salinan cookie dan laporan crash ditandai sensitif; `data_extraction_rules.xml` mengecualikan semua data dari cadangan awan dan pindah perangkat.
- S-14: cadangan bersandi ditulis sebagai `LCB3` (PBKDF2 600.000 putaran). `LCB2` dan `LCB1` tetap bisa dibaca. Versi 0.13 ke bawah tidak bisa membaca `LCB3`.
- S-15: profil terhapus yang masih dimuat WebView dikosongkan (cookie dan data situs) saat itu juga, dan antrean hapus dicoba lagi di `onResume`.
- S-17: paling banyak 5.000 host baru per sesi dan 20.000 host tersimpan per profil.
- S-21: sandi ekspor dikosongkan setelah dipakai.

**Tidak dikerjakan, dengan alasan.** S-04 (media lewat MediaPlayer): mengubah properti proxy seluruh proses berisiko dan dugaannya belum terbukti. S-12 (FLAG_SECURE): akan mematikan tangkapan layar yang dipakai pemilik untuk melapor. S-16 selebihnya (menyembunyikan `PrismaDl`): perlu jalur pesan baru yang tidak bisa diuji di host. S-19, S-22, S-23, S-24: catatan, bukan celah.

## Perubahan 0.13.0

Enam permintaan pemilik sekaligus. Skema basis data 10: tabel `groups` dan kolom `profiles.grp`, `px_state`, `px_ms`, `px_cc`, `px_at`.

- **Titik tiga** (`Row.more`) menggantikan panah di kanan tiap baris dan memanggil `rowMenu`, sama dengan tekan lama.
- **Urut dan saring** (`Show` di `Db.kt`): `Show.Sort`, `Show.Only`, dan grup dirangkai menjadi WHERE/ORDER BY oleh `Db.shown`, dipakai `Db.query` dan `Db.ids` sehingga "Pilih semua" selalu sama dengan yang tampil. Urut nama menghitung angka di akhir nama sebagai angka ("Akun 2" sebelum "Akun 10"). Hanya urutan yang disimpan (SharedPreferences `list`); saringan dan grup sengaja kembali ke semua supaya profil tidak tampak "hilang".
- **Grup:** `Db.addGroup` mengembalikan grup yang namanya sudah ada (tanpa membedakan huruf besar), paling banyak `MAX_GROUPS` (200), nama dipotong 40 huruf, warna adalah indeks ke `Palette.avatars`. Menghapus grup tidak menghapus profil. Di cadangan grup dibawa sebagai nama (`group`, `groupColor`) dan saat impor digabung ke grup bernama sama.
- **Cek proxy massal** (`ProxyCheck.kt`): tiap proxy yang berbeda dicek sekali lewat `Core.check` (permintaan ip-api.com yang sama dengan "Tes proxy"), `WORKERS` = 8 sekaligus, batas 12 detik, lambat mulai 3000 ms. Hasil ditulis `Db.setCheck` ke semua profil yang memegang proxy itu. `Db.update` dan `Db.setProxies` menghapus hasil begitu proxy berubah. "Berhenti" melaporkan selesai seketika; cek yang sedang berjalan dibiarkan habis waktunya tanpa dicatat. Hasil cek tidak ikut cadangan (dicek dari ponsel lain tidak berlaku di sini). `ProxyCheck.probe` bisa diganti; uji memakainya supaya tidak menyentuh jaringan.
- Kata **"Tidak tersambung"** dipakai untuk hasil cek, karena **"Proxy mati"** sudah berarti sakelar proxy dimatikan pengguna.
- **Ganti proxy massal** (`Bulk.spread`, `Db.setProxies`): proxy dibagikan berurutan mengikuti urutan daftar, bergiliran bila kurang. Daftar tanpa satu pun baris valid ditolak, jadi salah tempel tidak bisa mencabut proxy banyak profil. Sakelar proxy tiap profil dibiarkan; zona waktu proxy lama dikosongkan agar dibaca ulang.
- **Tutup semua tab** (`Db.clearTabs`) untuk profil terpilih atau satu profil lewat menu.
- Belum diuji di ponsel: tampilan baris (label grup, titik tiga, tiga tombol saring) di layar sempit, dan cek massal dengan proxy sungguhan (di host jawabannya dibuat-buat).

## Perubahan 0.12.0

- `tools/rilis.py`: menerbitkan `dist/*.apk` sebagai rilis GitHub (tag `v<versi>` pada HEAD `main`) dan mengunggah arm64 serta universal ke Gofile. Jalankan setelah `tools/mesin.sh kirim`: `GH_TOKEN=<token> python tools/rilis.py 0.12.0 "catatan"`.

- **Jumlah tab dan terakhir dibuka di daftar profil** (permintaan pemilik, yang sering lupa profil mana yang terakhir dibuka). Baris ketiga tiap profil: `N tab · Dibuka …`, `0 tab · Belum pernah dibuka`, atau `N tab · Terakhir dibuka …` berwarna `tint` untuk satu profil yang paling akhir dibuka. Kata-katanya dibuat `Ago.phrase`/`Ago.line` di `Db.kt` (baru saja, N menit lalu, N jam lalu, kemarin HH.mm, N hari lalu, tanggal).
  - Jumlah tab adalah jumlah baris `tabs` profil itu, yaitu tab yang disimpan `BrowserActivity.save()` saat profil ditinggalkan (hanya alamat `http(s)`), dihitung lewat subkueri di `Db.query`.
  - Skema basis data 9: kolom `profiles.opened`. `last_used` (sudah ada sejak 0.1) tetap jam dinding saat profil dibuka dan dipakai untuk tampilan; `opened` adalah urutan buka yang tidak pernah mundur (`MAX(jam, MAX(opened) + 1)` di `Db.touch`). Dipisah karena jam ponsel bisa dimundurkan: dengan jam saja, penanda "Terakhir dibuka" akan menempel di profil yang salah. Saat migrasi `opened` diisi dari `last_used`.
  - `lastUsed` ikut `backup.json` dan berkas satu-profil. Saat impor, waktu yang belum tiba dipotong ke saat itu, dan profil impor tidak mengalahkan profil yang dibuka di ponsel ini sesudahnya.
  - Waktu relatif dihitung saat baris digambar dan daftar dimuat ulang di `onResume`; tidak ada pewaktu yang menyegarkannya selagi daftar didiamkan.
  - Profil yang gagal dibuka karena WebView terlalu lama tidak dihitung sebagai dibuka (`db.touch` dipanggil setelah pemeriksaan dukungan).
- Belum diuji di ponsel, dan tidak bisa diuji di host karena layar browser di host berhenti di pemeriksaan dukungan WebView: bahwa `db.touch` terpanggil saat profil dibuka dan `save()` menulis tab saat profil ditinggalkan. Keduanya kode lama (tab yang diingat sudah dipakai pemilik), tetapi tampilannya baru.

## Perubahan 0.11.1

- **Penomoran profil baru mengikuti nama, bukan id** (laporan pemilik). Nama usulan "Profil N" dan penomoran Buat massal tadinya memakai `MAX(_id) + 1`. Id tidak pernah dipakai ulang (`AUTOINCREMENT`, sengaja: nama profil WebView adalah `p<id>` dan data profil lama tidak boleh terwarisi), jadi setelah menghapus profil atau mengimpor cadangan, nomornya melompat: buat 5, hapus semua, buat satu ("Profil 1", id 6), buat lagi → "Profil 7". Sekarang `Db.highestNumber(prefix)` mencari N tertinggi di antara profil yang ada bernama "<awalan> N"; tiap awalan dihitung sendiri. Celah di tengah tidak diisi supaya tidak ada dua profil bernama sama. Id tetap tidak dipakai ulang.

## Perubahan 0.11.0

Dua fitur dan tiga perbaikan yang ditemukan oleh uji tekanan untuk fitur itu.

- **Cadangan otomatis** (`AutoBackup.kt`). Pengaturan di `SharedPreferences` "auto-backup" (bukan di basis data, karena izin folder berlaku per perangkat). Dua pemicu: `BackupJob` (JobScheduler, tiap 6 jam hanya memeriksa apakah sudah waktunya; `setPersisted`, karena itu ada izin `RECEIVE_BOOT_COMPLETED`) dan `AutoBackup.kick` dari `MainActivity.onResume` serta saat browser atau layar Cookie terakhir ditutup, karena banyak ponsel tidak menjalankan job aplikasi yang "ditidurkan". Tidak memakai WorkManager supaya dependensi tetap satu.
  - Folder lewat SAF (`ACTION_OPEN_DOCUMENT_TREE` + izin tetap), dibungkus antarmuka `AutoBackup.Folder` supaya bisa diuji dengan direktori biasa.
  - Aturan: berkas baru dihitung berhasil hanya setelah dibaca ulang dari folder (`Backup.verify`) dan jumlah profilnya cocok; berkas setengah jadi dihapus, juga bila aplikasi dimatikan di tengah (namanya dicatat di `pending` sebelum menulis); yang dihapus untuk rotasi hanya nama di daftar `good` milik pemasangan ini, jadi cadangan dari sebelum pasang ulang tidak pernah disentuh; tidak menulis saat ada profil terbuka (`BrowserActivity.open`, juga dinaikkan layar Cookie) dan berhenti di tengah bila ada yang dibuka; tidak menulis saat jumlah profil nol; setelah gagal menunggu satu jam.
  - `AutoBackup.warning` memberi peringatan paling banyak sekali sehari bila kegagalan sudah lebih lama dari satu jadwal ditambah sehari.
- **Ekspor satu profil** (`Backup.exportProfile`): gzip dari JSON yang sama dengan `backup.json`, satu profil, opsional dibungkus `LCB2`. `Backup.kind` membacanya sebagai `JSON_ONLY`, sehingga Impor langsung menambahkannya. Sejak versi ini JSON profil juga memuat `tabs`; saat impor hanya alamat `http(s)` yang diterima dan paling banyak 100.
- **Perbaikan: salinan basis data di dalam cadangan bisa rusak** bila thread lain menulis saat berkasnya disalin. `Backup.copyDatabase` sekarang menyalin sambil memegang kunci tulis dengan WAL kosong. Dengan salinan lama, uji `backupsStayWholeWhileEverythingElseIsGoingOn` gagal dengan `database disk image is malformed`.
- **Perbaikan: `Db.jar` membaca teks cookie dalam beberapa kueri terpisah**; penghapusan atau penggantian di tengahnya memberi teks kosong atau campuran. Sekarang dalam satu transaksi. Ekspor juga membekukan daftar id profil lebih dulu, dan jar yang tidak terbaca tidak lagi menggagalkan seluruh ekspor.
- **Perbaikan:** JSON cadangan yang bersarang tanpa batas ditolak pada kedalaman 32 (sebelumnya menghabiskan stack), dan berkas `JSON_ONLY` dibaca sampai habis sebelum transaksi impor disahkan, sehingga berkas terpotong tidak mengimpor sebagian.
- Belum diuji di ponsel: pemilih folder dan penulisan lewat penyedia dokumen yang sebenarnya (`TreeFolder`), apakah job berjalan di ponsel pemilik, dan ekspor/impor satu profil dari ponsel ke ponsel.

## Perubahan 0.10.1

Satu bug yang dilaporkan pemilik dari ponselnya pada 0.10.0, dan satu penguatan derau canvas:

- **Mode desktop per tab.** Mode desktop tadinya milik profil; menu mengganti seluruh profil tetapi hanya memuat ulang tab di layar, sehingga tab lain tetap dengan tata letak lamanya sementara menu mengaku mode baru. Sekarang `Tab.desktop` dan `SavedTab.desktop` (skema 8, kolom `tabs.desktop`; tab yang sudah terbuka mewarisi mode profilnya saat migrasi). `Profile.desktop` menjadi mode awal tab baru. Tab yang dibuka halaman lewat jendela baru mewarisi mode tab pembukanya.
- **Derau canvas juga mengenai teks di latar kosong.** Di 0.10.0 sebuah piksel hanya diubah kalau warnanya berbeda dari tetangganya. Tepi huruf yang dihaluskan di latar transparan berwarna sama dan hanya berbeda opasitasnya, jadi gambar yang hanya berisi teks di latar kosong tidak berubah. Ini ditemukan lewat uji baru di `tools/guard_test.js` (skrip 0.10.0 gagal di uji itu), bukan di ponsel: halaman canvas browserleaks juga menggambar bidang berwarna, dan di sana 0.10.0 sudah bekerja. Sekarang "berdetail" berarti berbeda di salah satu dari empat kanal; piksel padat diubah warnanya, piksel tembus pandang diubah opasitasnya, karena canvas menyimpan warna terkalikan opasitas dan perubahan warna kecil di piksel seperti itu hilang. Canvas tiruan di uji sekarang meniru kehilangan itu.
- Terbukti di ponsel pemilik (0.10.0): celah bingkai tertutup, `iframe.contentWindow` menampilkan zona proxy (`sources/prisma-0100-iframe-ponsel.png`); dengan sidik jari acak menyala, Signature canvas di browserleaks berubah dari `8A8ED6B8…` (dimiliki 1.211 pengguna lain, sakelar mati, `sources/prisma-0100-canvas-ponsel.png`) menjadi `D8DA979A…` yang unik (`sources/prisma-0100-sidik-jari-b-ponsel.png`).
- Belum terbukti di ponsel: Signature berbeda antara dua profil dan tetap sama saat profil dibuka lagi, derau WebGL dan audio, perubahan derau 0.10.1, dan mode desktop per tab.

## Perubahan 0.10.0

Satu skrip halaman, `app/src/main/assets/guard.js`, menggantikan `Web.RTC_GUARD_JS` dan `assets/tz.js`. `Web.guardScript(ctx, seed, rtc, zone, fp)` menempelkan pengaturannya dan `BrowserActivity.guard()` menyuntikkannya sebelum skrip halaman.

- **Celah bingkai (ditemukan di ponsel pemilik pada 0.9.0):** lewat `iframe.contentWindow` dari bingkai kosong, halaman masih melihat zona waktu ponsel, karena WebView tidak menjalankan skrip awal dokumen di bingkai `about:blank` buatan halaman. Bukti: `sources/prisma-090-celah-iframe-ponsel.png`. Sekarang skrip memasang dirinya ke setiap bingkai se-asal: saat `contentWindow`/`contentDocument` dibaca, saat simpul disisipkan (`appendChild`, `insertBefore`, `append`, `innerHTML`, `insertAdjacentHTML`, `document.write`, dan sejenisnya), dan lewat `MutationObserver` untuk bingkai dari markup halaman. Di dalam bingkai, skrip dijalankan dengan `eval` milik bingkai itu supaya objeknya berasal dari bingkai itu sendiri; kalau halaman melarang `eval` (CSP), hasil yang sama dibangun dari jendela induk.
- Skrip mengenali jendela yang sudah digarap lewat kunci rahasia per profil (`Function.prototype.toString.call(kunci)`), jadi tidak ada penanda yang bisa dicari halaman.
- **Sidik jari acak:** skema basis data 7, kolom `fp_on` dan `fp_seed`. Setiap profil mendapat angka acak 64-bit saat dibuat (profil lama saat migrasi). Skrip hanya menerima turunan SHA-256 dari angka itu. Derau: bit terendah beberapa piksel pada `toDataURL`, `toBlob`, `getImageData`, dan `readPixels` WebGL, hanya di tempat yang berdetail (piksel berbeda dari tetangganya), sehingga canvas kosong dan bidang warna rata tetap persis seperti digambar; sampel audio pada `getChannelData`, `copyFromChannel`, dan `getFloatFrequencyData` dikalikan faktor yang sangat dekat dengan 1. Derau diterapkan dua kali sama hasilnya dengan sekali.
- `fpOn` dan `fpSeed` ikut cadangan, jadi sidik jari profil tetap sama setelah pindah ponsel. Duplikat profil mendapat angka baru.
- Sengaja tidak diubah: `hardwareConcurrency`, `deviceMemory`, string GPU, ukuran layar, font. Web worker melihat nilai asli, sehingga mengubahnya di halaman saja justru menjadi tanda penyamaran.
- Uji: `tools/guard_test.js` menjalankan skrip di konteks V8 terpisah (tiap "jendela" punya `Date`, `Function`, dan `eval` sendiri) dengan DOM, canvas, dan audio tiruan, termasuk bingkai yang melarang `eval`. `tools/tz_shim_test.js` tetap menguji aritmetika jam.
- Belum diuji di WebView nyata: derau sidik jari, dan penutupan celah bingkai.

## Perubahan 0.9.0

Fitur: zona waktu ikut proxy (sejak 0.14.0 bernama "Zona waktu ikut IP"), per profil, mati secara bawaan.

- Skema basis data 6: kolom `tz_on` dan `tz` di `profiles` (`Db.onUpgrade` langkah `< 6`). Keduanya ikut cadangan (`tzOn`, `tz`).
- Inti Rust meminta kolom `timezone` dari ip-api saat mengetes proxy. `BrowserActivity.findZone` memanggilnya saat profil dibuka. Kalau zona belum diketahui, halaman pertama ditahan sampai jawaban datang (paling lama 8 detik); kalau sudah diketahui, zona lama dipakai dan pengecekan berjalan di latar untuk pembukaan berikutnya.
- `app/src/main/assets/tz.js` disuntikkan sebelum skrip halaman (`Web.tzScript`). Skrip ini mengganti `Date` (pembuat, pembaca, penyetel, `toString`, `toLocale*`, `parse`) dan `Intl.DateTimeFormat` supaya memakai zona tujuan, dan membuat fungsi penggantinya mengaku sebagai fungsi bawaan lewat `Function.prototype.toString`.
- `Web.zone` hanya menerima nama zona berbentuk IANA, karena nama itu ditempel ke dalam skrip.
- `tools/tz_shim_test.js` membandingkan skrip dengan proses Node yang jamnya benar-benar disetel ke zona tujuan: 13 zona, sekitar 297 ribu pemeriksaan. Selisih yang diketahui dan diterima: nama zona dalam kurung (`Standard`/`Summer`) pada tahun-tahun ketika sebuah zona mengganti offset standarnya (London 1968-71, Lord Howe 1981, Casablanca 1984), dan nama dalam kurung untuk tanggal sebelum 1970 atau setelah 2037, tempat V8 sendiri memakai tahun pengganti.
- Yang tidak dicakup: web worker (skrip awal dokumen tidak berjalan di sana), bahasa (`navigator.language` dan header `Accept-Language`), dan sidik jari perangkat. Bahasa sengaja tidak diubah: WebView tidak memberi cara mengganti `Accept-Language` untuk semua permintaan, sehingga JavaScript dan header akan saling bertentangan.
- Belum diuji di WebView nyata.

## Perubahan 0.8.0

Fitur: hapus banyak profil (mode pilih di `MainActivity`, `Db.deleteMany` dalam satu transaksi, `Db.ids` untuk "Pilih semua" yang mengikuti pencarian).

Bug yang ditemukan lewat pembacaan seluruh kode dan ditutup:

- Sandi ekspor hilang kalau Android menutup layar utama saat pemilih berkas terbuka, sehingga cadangan ditulis tanpa enkripsi. Sandi kini ikut `onSaveInstanceState`.
- "Buka di tab baru" memuat alamat apa pun (`file:`, `content:`, `javascript:`). Kini hanya `http`, `https`, dan `about:blank` (`Web.loadable`), dan `allowFileAccess`/`allowContentAccess` dimatikan.
- WebRTC membocorkan IP asli di profil ber-proxy. `Web.RTC_GUARD_JS` disuntikkan sebelum skrip halaman dan menghapus konstruktor WebRTC, termasuk di iframe se-asal. Ini menutup jalur yang dipakai halaman uji kebocoran dan pelacak umum; halaman yang sengaja dibuat untuk mengakalinya belum tentu tertahan, dan hasilnya di WebView nyata belum diuji.
- Menyalin cookie di atas batas papan klip (sekitar 1 MB) menutup aplikasi. Kini ditolak dengan pesan di atas 400.000 karakter.
- Berkas cookie kosong dilaporkan "Tersimpan" kalau layar cookie ditutup sistem saat pemilih berkas terbuka. Kini berkas kosong dihapus dan pengguna diminta mengulang.
- Tidak ada aplikasi pemilih berkas: `ActivityNotFoundException` kini ditangkap.
- Pustaka inti tidak termuat (APK untuk arsitektur lain): layar memanggil `Native`, yang mengubah `LinkageError` menjadi pesan.
- Runtime Tokio yang gagal dibuat tidak lagi `panic` (dengan `panic = "abort"` itu menutup aplikasi); `start` dan `check` mengembalikan galat.
- Nama profil baru berulang setelah ada profil yang dihapus. Penomoran kini memakai id tertinggi (`Db.lastId`).
- `Db.insert` memakai `insertOrThrow`; gagal menyimpan ditampilkan sebagai pesan.
- Batas 100 tab per profil dan 200 baris di lembar bookmark dan unduhan.
- Ekspor yang gagal menghapus berkas setengah jadinya. Pencarian profil kini meng-escape `\`.
- Pembacaan cookie bertahap dibatalkan saat profilnya dihapus. `Downloads.finish` disinkronkan. Teks lokasi unduhan benar di Android 8 dan 9.
- Antrean penghapusan data WebView dikerjakan 8 profil per giliran, dan profil yang tidak pernah dibuka langsung dicoret.

Catatan kejadian: saat mengerjakan 0.8.0, mesin kerja diganti dan beberapa berkas di folder kerja kembali ke isi lama (ditambal byte nol) atau terpotong. Berkas dipulihkan dari repositori lalu perubahan diterapkan ulang. Karena itu repositori didorong setiap kali ada perubahan yang lulus uji, bukan hanya saat rilis.

## Status verifikasi

Lulus di host (jalankan `sh test.sh`): Rust 8 + 2 fuzz, `BackupTest` 19, `CookieFlowTest` 8, `DownloadTest` 7, `OldAndroidTest` 6 (dua uji di tiga versi Android), `ScreensTest` 8, `StressTest` 7.

Dikonfirmasi pemilik di ponsel: proxy berfungsi (v0.1); 0.5.0 terpasang dan membuka situs, dengan nama baru dan tombol bintang tampil (tangkapan layar pemilik).

**Belum pernah dijalankan di perangkat Android sungguhan:**

- Pemulihan penuh ("Pulihkan semuanya"): tata letak `app_webview` dan mulai ulang proses.
- Pembacaan cookie lewat `getCookieInfo` pada WebView nyata.
- Tab dan `onCreateWindow`.
- Bookmark dan tombol bintang.
- Mode desktop: apakah situs benar-benar menyajikan versi desktop.
- Unduhan: penyimpanan lewat MediaStore, unduhan HTTPS lewat penerus Rust, dan jalur `blob:` (jembatan JavaScript dan `HOOK_JS`) pada WebView nyata.
- Menu tahan-lama, cari di halaman, video layar penuh, pemulihan tab.
- Ikon di launcher dan blur lembar (API 31+).

Laporan pemilik di v0.1 bahwa ekspor/impor menghilangkan sesi sudah diperbaiki di 0.3.0, tetapi perbaikannya belum dikonfirmasi di ponsel. Tanyakan hasil tesnya lebih dulu.

## Yang sudah dicoba dan gagal

- **Emulator Android tanpa KVM.** Image `google_apis` boot sekali dalam 12 menit lalu Play Services ANR dan aplikasi dimatikan. Image `aosp_atd` dan `default` android-35 tidak pernah selesai boot. Jangan diulang di mesin tanpa `/dev/kvm`. Di mesin dengan KVM, `tools/emulator_test.sh` bisa dipakai.
- **Membaca SQLite Cookies milik Chromium langsung.** Pemetaan nama profil ke folder dan penguncian berkasnya tidak diketahui.
- **Blur sungguhan di belakang bilah mengambang.** Terlalu berat. Hanya blur jendela lembar yang dipakai.

## Cara membangun

Butuh JDK 17, Android SDK (platform 35, build-tools 35.0.0), NDK 27.2.12479018, Gradle 8.10.2, Rust dengan target `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`, dan `cargo-ndk`.

```sh
export ANDROID_HOME=/path/android-sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/27.2.12479018
export GRADLE=/path/gradle-8.10.2/bin/gradle   # atau gradle di PATH

sh test.sh    # uji host, juga merender layar ke app/build/shots/
sh build.sh   # APK rilis ke dist/
```

Uji Robolectric mengunduh android-all dari Maven pada jalan pertama, jadi butuh jaringan.

## Kunci tanda tangan

Kunci rilis **tidak ada di repositori**. Dua berkas ini disimpan pemilik proyek dan disalin ke akar proyek sebelum `sh build.sh`; keduanya ada di `.gitignore`:

- `prisma.jks`: keystore. Sampai 0.7.3 berkas ini bernama `litecontainer.jks`; isinya sama, hanya namanya yang diganti.
- `keystore.properties`: empat baris `storeFile`, `storePassword`, `keyAlias`, `keyPassword`.

Yang perlu diketahui:

- SHA-256 berkas keystore: `87d705d14fd060483b68afbb1f19189f4cca7e5ca6c74d961aad8e74fe16ae50`
- SHA-256 sertifikat pada APK rilis: `aaa03b4fa2c04dcf14b952ccc16977e5dd4acb410588301fab388e7c8e8635a3`
- Tanpa `keystore.properties`, `build.sh` berhenti dengan pesan galat. `NEW_KEY=1 sh build.sh` membuat kunci baru beserta `keystore.properties`-nya, tetapi APK hasilnya tidak bisa menimpa pemasangan resmi: pengguna harus mengekspor cadangan, mencopot aplikasi, memasang yang baru, lalu memulihkan. APK dari GitHub Actions dibuat dengan cara ini.
- Setelah membangun, cocokkan sertifikatnya: `apksigner verify --print-certs dist/app-arm64-v8a-release.apk`.

## APK acuan

Aplikasi yang digantikan, `ContainerBrowser-1.7-pro-cookie3.apk` (sekitar 32 MB, SHA-256 `5b92e072117790ea047b7910b2f56adbfceac4aea68643813fef14e4d2bde6cb`), ada di workspace asal pada `sources/` dan juga tidak ikut arsip. Berkas itu milik pihak ketiga dan hanya dipakai sebagai pembanding fitur dan ukuran; tidak ada kodenya yang dipakai di proyek ini dan tidak diperlukan untuk membangun.

## Prosedur kerja

Tidak ada berkas skill khusus proyek. Seluruh prosedur yang dipakai selama pengembangan ada di bagian ini dan di skrip `build.sh`, `test.sh`, dan `tools/`.

### Menambah fitur

1. Ubah kode. Untuk UI, pakai komponen di `Ui.kt` (`Sheet`, `field`, `toggleRow`, `iconButton`, `Glyph`); jangan menambah pustaka.
2. Kalau menyentuh basis data: naikkan versi di `Db`, tambah langkah di `onUpgrade`, ikutkan kolom baru di `Backup.export` dan `importMerge`, dan di "Duplikat" pada `MainActivity`.
3. Tambah uji: logika dan cadangan di `BackupTest`, alur cookie di `CookieFlowTest`, layar di `ScreensTest` (tambahkan juga `shot(...)` supaya layar baru ikut dirender).
4. `sh test.sh`, lalu lihat PNG di `app/build/shots/` dalam mode terang dan gelap. Periksa teks terpotong dan kontras.

### Merilis

1. Naikkan `versionCode` dan `versionName` di `app/build.gradle.kts`.
2. `sh test.sh` harus lulus semua, dan `gradle :app:lintRelease` tanpa galat.
3. `sh build.sh`. Hasilnya di `dist/`: `app-arm64-v8a-release.apk` (untuk hampir semua ponsel), `app-armeabi-v7a-release.apk`, `app-x86_64-release.apk`, `app-universal-release.apk`.
4. Periksa hasil: `aapt2 dump badging dist/app-arm64-v8a-release.apk` (versi dan label) dan `apksigner verify --print-certs` (sertifikat harus sama dengan di atas).
5. Salin render ke `shots/`: `rm -rf shots && mkdir shots && cp app/build/shots/*.png shots/`.
6. Samakan repositori dengan folder kerja: salin berkas yang berubah ke klon git, `git diff` untuk memeriksa, commit, lalu `git push` ke `main` di https://github.com/BeforeCT/PRISMA. Folder kerja adalah sumber utama; repositori tidak boleh berisi perubahan yang tidak ada di folder kerja, dan sebaliknya. Pastikan `prisma.jks` dan `keystore.properties` tidak ikut (`git ls-files | grep -iE "jks|keystore"` harus kosong).
7. Tunggu GitHub Actions untuk commit itu lulus.
8. Terbitkan rilis di GitHub: tag `v<versi>` pada commit tadi, lampirkan keempat APK dari `dist/` dengan nama `Prisma-<versi>-arm64.apk`, `-universal.apk`, `-armv7.apk`, `-x86_64.apk`, dan `SHA256SUMS.txt`. Catatan rilis menyebut apa yang berubah dan apa yang belum diuji di ponsel.
9. Bersihkan: `rm -rf app/build .gradle build .kotlin local.properties`.
10. Laporkan terpisah mana yang lulus di host dan mana yang belum dicoba di ponsel.

### Alat di `tools/`

- `tz_shim_test.js`: uji diferensial skrip zona waktu terhadap jam asli (sekitar dua menit). Dipanggil `test.sh` kalau `node` ada.
- `mesin.sh`: mulai bekerja di mesin baru. `alat` memasang JDK 17, Gradle 8.10.2, Android SDK/NDK, Rust, dan cargo-ndk di `$HOME` lalu menulis `$HOME/prisma-env.sh`; `periksa` membandingkan folder ini dengan GitHub dan memeriksa kunci rilis; `pulihkan` menyamakan folder ini dengan GitHub tanpa menyentuh berkas kunci; `kirim "pesan"` menyalin, commit, dan push. Tiga yang terakhir butuh `GH_TOKEN` di lingkungan; token tidak pernah ditulis ke berkas.
- `guard_test.js`: uji skrip halaman (WebRTC, bingkai, derau sidik jari) di konteks V8 terpisah. Dipanggil `test.sh` kalau `node` ada. Menggantikan `rtc_guard_test.js`.
- `rtc_guard_test.js` (sudah dihapus di 0.10.0): menjalankan `Web.RTC_GUARD_JS` (diambil dari `Db.kt`) di Node terhadap halaman tiruan. Dipanggil `test.sh` kalau `node` ada.

- `socks5_test_server.py PORT USER PASS`: server SOCKS5 dengan autentikasi, mencetak satu baris per koneksi. Dipakai untuk memastikan lalu lintas profil benar-benar lewat proxy.
- `emulator_seed.py FILE.sql`: membuat SQL berisi 1000 profil untuk uji kelancaran daftar.
- `emulator_test.sh`: memasang APK di emulator dan menjalankan uji asap. Hanya berguna di mesin dengan KVM.

### Menguji di ponsel (belum bisa dilakukan agen)

Minta pemilik menjalankan dan melaporkan: login di satu profil lalu "Pulihkan semuanya" di ponsel lain; salin cookie sebagai JSON dan tempel ke Cookie-Editor; buka tautan yang membuat tab baru; mode desktop di situs yang punya tampilan seluler berbeda; "Cek IP di tab baru" dengan proxy menyala dan mati.

## Ide lanjutan yang belum dikerjakan

- Folder atau urutan manual untuk bookmark.
- Unduhan yang berlanjut setelah profil ditutup, dan melanjutkan unduhan yang terputus.
- Riwayat penjelajahan per profil.
- Izin situs (kamera, mikrofon, lokasi); sekarang semuanya ditolak.
- Grup atau label profil.
