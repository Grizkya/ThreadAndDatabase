# TodoFokusApp

Aplikasi **To-Do List dengan Countdown Fokus** (Java Swing). Setiap tugas punya durasi fokus yang dihitung mundur seperti Pomodoro, dan statusnya disimpan ke database MySQL lewat JDBC.

## Fitur

- Tambah dan hapus tugas dengan durasi sendiri (menit dan detik).
- Start / Resume, Pause, dan Stop / Reset countdown.
- Progress bar dan label waktu diperbarui tiap detik tanpa freeze.
- Hanya satu tugas aktif pada satu waktu.
- Saat waktu habis, tugas otomatis `DONE` dan `jumlah_sesi` bertambah.
- Status tersimpan otomatis saat window ditutup.

## Struktur File

```
TodoFokusApp/
├── TodoFokusApp.java                 # Seluruh kode (model, DAO, UI)
├── todo.sql                          # Skrip pembuatan database dan tabel
└── lib/
    └── mysql-connector-j-8.4.0.jar   # Driver JDBC (unduh sendiri)
```

## Prasyarat

- JDK 8 atau lebih baru (disarankan JDK 17)
- MySQL Server yang sedang berjalan
- MySQL Connector/J, taruh `.jar` di folder `lib/`
- Database `toDo` dan tabel `tugas`, dibuat lewat `todo.sql` (lihat bagian berikut)

## Database (`todo.sql`)

File `todo.sql` berisi perintah SQL untuk membuat database `toDo` dan tabel `tugas`. Tabel ini menyimpan satu baris per tugas:

| Kolom | Keterangan |
|---|---|
| `id` | Primary key, auto-increment |
| `judul` | Judul tugas (maksimal 120 karakter) |
| `durasi_detik` | Durasi fokus total (default 1500 detik = 25 menit) |
| `sisa_detik` | Sisa waktu terakhir yang tersimpan |
| `status` | `PENDING`, `RUNNING`, `PAUSED`, atau `DONE` |
| `jumlah_sesi` | Jumlah sesi fokus yang sudah selesai |
| `diperbarui_pada` | Timestamp yang otomatis berubah tiap data di-update |

Cara mengimpor:

```bash
mysql -u root -p < todo.sql
```

Atau buka `todo.sql` di MySQL Workbench / phpMyAdmin, lalu jalankan.

## Cara Menjalankan

1. Impor `todo.sql` (lihat bagian Database di atas).
2. Sesuaikan `DB_URL`, `DB_USER`, dan `DB_PASS` di bagian atas `TodoFokusApp.java`.
3. Kompilasi:
   ```bash
   javac TodoFokusApp.java
   ```
4. Jalankan (Windows memakai `;`, Linux/macOS memakai `:`):
   ```bash
   java -cp ".;lib/mysql-connector-j-8.4.0.jar" TodoFokusApp
   ```

## Cara Memakai

1. Isi judul, menit, dan detik, lalu klik **Tambah** (untuk demo, pakai 0 menit 10 detik).
2. Pilih tugas di tabel, lalu klik **Start / Resume**.
3. **Pause** menjeda dan menyimpan sisa waktu. **Stop / Reset** mengembalikan tugas ke durasi penuh (`PENDING`).
4. **Hapus** menghapus tugas yang dipilih.

## Penjelasan Kode

### Struktur kelas

| Kelas | Peran |
|---|---|
| `Status`, `Tugas` | Model: enum status dan data satu tugas |
| `TugasDao` | Semua query JDBC: `findAll`, `insert`, `updateProgress`, `delete`, `pulihkanStatusRunning` |
| `TugasTableModel` | Menyuplai data ke `JTable` |
| `TodoFokusApp` | Tampilan Swing, kontrol countdown, dan pengelolaan thread |

DAO memakai `try-with-resources` agar koneksi selalu tertutup, dan `PreparedStatement` agar aman dari SQL injection.

### Tiga thread

| Thread | Tugas |
|---|---|
| **EDT** | Menggambar UI dan menangani klik tombol |
| **countdown** (`ScheduledExecutorService`) | Menjalankan `tick()` tiap 1 detik |
| **database** (`ExecutorService`) | Menjalankan semua query secara berurutan |

Komponen Swing hanya boleh diubah dari EDT, jadi thread lain mengirim perubahan lewat `SwingUtilities.invokeLater`.

### State countdown

- `AtomicBoolean running`: penanda ada countdown yang berjalan.
- `AtomicInteger sisaDetik`: sisa waktu tugas aktif.
- `Tugas aktif`: hanya satu, sehingga aturan satu tugas aktif terjaga.
- `synchronized(lock)`: membuat langkah "cek, kurangi, kirim ke UI" berjalan utuh, sehingga tick yang terlambat tidak mengubah nilai setelah Pause.

### Alur utama

- **`mulai()`**: menolak jika ada tugas lain berjalan atau tugas sudah `DONE`, lalu set status `RUNNING` dan menjadwalkan `tick()`.
- **`tick()`**: mengurangi `sisaDetik`, memperbarui label, progress bar, dan tabel di EDT, lalu memanggil `selesai()` jika sisa 0. Database tidak disentuh.
- **`selesai()`**: status `DONE`, `jumlahSesi++`, simpan, lalu bunyi `beep` dan dialog.
- **`jeda()`**: menghentikan jadwal tick, status `PAUSED`, simpan sisa waktu.
- **`hentikan()`**: sisa dikembalikan ke durasi penuh, status `PENDING`.
- **`tutupAplikasi()`**: jika masih berjalan, simpan sebagai `PAUSED`, matikan thread, tunggu antrean simpan selesai, lalu keluar.

### Kapan database diperbarui

Database tidak di-update tiap detik, hanya pada:

1. Start / Resume
2. Pause
3. Stop / Reset
4. Waktu habis
5. Window ditutup

Semua penyimpanan lewat `simpanAsync()` di thread database, jadi UI tidak menunggu query. Jika aplikasi mati mendadak, tugas `RUNNING` dipulihkan menjadi `PAUSED` saat aplikasi dibuka lagi.

### Siklus status

```
PENDING --Start--> RUNNING --Pause--> PAUSED --Resume--> RUNNING
RUNNING --waktu habis--> DONE
RUNNING / PAUSED / DONE --Stop/Reset--> PENDING
```

## Hasil

<img width="880" height="687" alt="image" src="https://github.com/user-attachments/assets/852a23df-eb90-4301-8082-22dde18d8aed" />

## Pemecahan Masalah

| Masalah | Solusi |
|---|---|
| `No suitable driver found` | File `.jar` belum masuk classpath. Periksa perintah `java -cp`. |
| `Access denied for user` | Periksa `DB_USER` dan `DB_PASS`. |
| `Unknown database` | Pastikan database `toDo` ada. Di Linux, huruf besar dan kecil dibedakan. |
| `Communications link failure` | MySQL belum berjalan atau port bukan 3306. |

## Identitas

| | |
|---|---|
| **Nama** | Ghaitsa Rizky Amalia |
| **NIM** | F1D02510052 |
