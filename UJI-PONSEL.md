# Uji Prisma di ponsel

Semua uji otomatis berjalan di komputer dengan WebView tiruan. Daftar ini berisi hal yang hanya bisa dibuktikan di ponsel. Kira-kira 30 menit. Catat merek ponsel, versi Android, dan versi "Android System WebView" (Setelan > Aplikasi).

Kalau aplikasi tertutup sendiri di langkah mana pun: buka lagi, ketuk **Salin laporan** pada lembar "Aplikasi sempat tertutup sendiri", dan simpan teksnya bersama nomor langkahnya. Kalau lembar itu tidak muncul, crash-nya terjadi di luar kode Kotlin (inti proxy atau WebView); catat langkahnya saja.

Untuk log lengkap lewat kabel USB: `adb logcat -b crash -b main -d > log.txt` segera setelah kejadian. Pesan "ANR in app.lite.container" berarti aplikasi macet, bukan crash.

## 1. Pasang dan buka

1. Pasang APK menimpa versi lama. Profil lama harus masih ada.
2. Buka satu profil dengan proxy, kunjungi `https://api.ipify.org`. IP yang tampil harus IP proxy.
3. Matikan proxy lewat menu, muat ulang. IP berubah ke IP asli. Nyalakan lagi.

## 2. Buat massal

1. **Massal** > jumlah 1000, tanpa proxy, halaman awal `x.com` > **Buat profil**. Catat berapa detik sampai selesai.
2. Gulir daftar dari atas ke bawah dengan cepat. Tidak boleh tersendat lama.
3. Cari "Profil 999". Hasil muncul segera.
4. Buka Profil 999. Halaman awalnya x.com.
5. Ulangi dengan 1000 profil dan 5 baris proxy. Buka dua profil berbeda, cek IP masing-masing.

## 3. Memori dan proses WebView

1. Di satu profil buka 15 tab situs berat (YouTube, X, Facebook, peta). Berpindah antar tab.
2. Tekan Home, buka 3 aplikasi berat lain, kembali ke Prisma. Yang diharapkan: tab dimuat ulang, aplikasi tidak tertutup.
3. Kalau muncul pesan bahwa halaman dimuat ulang karena memori, itu perilaku yang benar. Catat seberapa sering.
4. Dengan adb: `adb shell dumpsys meminfo app.lite.container` saat 15 tab terbuka. Catat baris TOTAL.

## 4. Macet saat menutup profil (ANR)

Ini satu-satunya dugaan macet yang belum terukur: saat profil dijeda, cookie dari setiap host yang pernah dimuat dibaca ulang. Sejak 0.7.3 pekerjaan itu dipotong-potong, baik saat menutup profil maupun saat membuka layar cookie, tetapi lamanya satu pembacaan di WebView asli belum pernah diukur.

1. Pakai satu profil untuk menjelajah 30 situs berita dan belanja yang penuh iklan (tiap situs menambah puluhan host).
2. Tekan Home. Aplikasi harus langsung hilang tanpa jeda.
3. Buka lagi, ketuk tombol cookie. Layar harus langsung terbuka; kalau cookie-nya banyak, tulisan "Memuat cookie…" tampil dulu. Catat berapa detik sampai daftarnya terisi.
4. Ulangi langkah 2 sepuluh kali berturut-turut dengan cepat.
5. Tutup profil itu, lalu segera tekan lama barisnya > **Duplikat beserta cookie**. Salinan boleh muncul sesaat kemudian, tetapi layar tidak boleh macet. Buka salinannya: akun yang tadi login harus masih login.
6. Tutup profil itu lagi, lalu segera mulai ekspor cadangan. Lembar "Mengekspor" harus langsung tampil.

## 5. Unduhan

1. Unduh berkas 50 MB lewat profil ber-proxy. Berkas muncul di folder Download dan ukurannya benar.
2. Matikan data seluler di tengah unduhan. Unduhan harus gagal dengan pesan, bukan crash.
3. Unduh gambar lewat tekan lama, dan satu berkas dari situs yang memakai tautan `blob:` (misalnya ekspor dari aplikasi web).

## 6. Cadangan

1. Ekspor dengan sandi saat ada 2000 profil. Catat lamanya dan ukuran berkas.
2. Hapus data aplikasi, pulihkan penuh dari berkas tadi. Aplikasi menutup dan membuka ulang; semua profil kembali dan satu akun yang tadinya login masih login.
3. Coba pulihkan berkas yang bukan cadangan (foto apa saja). Harus ditolak dengan pesan.

## 7. Gangguan

1. Putar layar saat lembar Massal terbuka, saat halaman dimuat, dan saat video layar penuh.
2. Ketuk satu profil dua kali dengan cepat. Hanya satu jendela profil yang terbuka.
3. Saat ekspor berjalan, tekan Home lalu kembali.
4. Perbarui "Android System WebView" dari Play Store saat satu profil terbuka, lalu kembali ke Prisma.
5. Setelan > Opsi pengembang > "Jangan simpan aktivitas" dinyalakan, lalu ulangi bagian 1 dan 3.
6. Mode hemat baterai menyala, biarkan profil di latar 10 menit, kembali.

## Yang perlu dilaporkan

Nomor langkah yang gagal, apa yang terlihat, laporan crash kalau ada, dan angka dari langkah 2.1, 3.4, 4.3, dan 6.1.
