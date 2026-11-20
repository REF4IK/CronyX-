package com.winlator.cmod.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class DriverResolver {
    private static final String TAG = "DriverResolver";
    private static final int RELEASES_PER_PAGE = 100;
    private static final int MAX_RELEASE_PAGES = 2;

    // Альтернативные зеркала для обхода блокировок
    private static final String[] GITHUB_MIRRORS = {
        "https://api.github.com/repos/",
        "https://gh.api.99988866.xyz/",
        "https://ghproxy.com/https://api.github.com/repos/",
        "https://mirror.ghproxy.com/https://api.github.com/repos/"
    };

    private static final String[] DEFAULT_DRIVER_REPOSITORIES = {
        "MrPurple666/purple-turnip",
        "crueter/GameHub-8Elite-Drivers",
        "K11MCH1/AdrenoToolsDrivers",
        "Weab-chan/freedreno_turnip-CI",
        "StevenMXZ/Adreno-Tools-Drivers"
    };

    private static final String PREFS_NAME = "DriverResolverPrefs";
    private static final String PREFS_CUSTOM_REPOS = "custom_repositories";
    private static final String PREFS_CUSTOM_REPO_NAMES = "custom_repository_names";

    private static final String CACHE_DIR = "driver_cache";
    private static final long CACHE_TTL_MS = 30L * 60L * 1000L;

    private final ExecutorService executor;
    private final Context context;
    private final SharedPreferences prefs;
    private final OkHttpClient httpClient;

    public static class DriverInfo {
        public String name;
        public String version;
        public String downloadUrl;
        public String repoName;
        public String description;
        public long size;
        public String publishedAt;

        public DriverInfo(String name, String version, String downloadUrl, String repoName) {
            this.name = name;
            this.version = version;
            this.downloadUrl = downloadUrl;
            this.repoName = repoName;
        }
    }

    public interface DriverSearchCallback {
        void onDriversFound(List<DriverInfo> drivers);
        void onError(String error);
    }

    public interface DriverDownloadCallback {
        void onProgress(int progress);
        void onComplete(Uri driverUri);
        void onError(String error);
    }

    public DriverResolver(Context context) {
        this.context = context;
        this.executor = Executors.newCachedThreadPool();
        this.prefs = new com.winlator.cmod.core.MmkvPreferences(PREFS_NAME);
        // DoH-клиент: keep-alive + обход блокировки DNS, с короткими таймаутами под API
        this.httpClient = DohOkHttp.get().newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build();
    }

    /** Список репозиториев известен заранее — можно показывать без сети. */
    public List<String> getRepositories() {
        Set<String> repos = new LinkedHashSet<>(Arrays.asList(DEFAULT_DRIVER_REPOSITORIES));
        repos.addAll(getCustomRepositories());
        return new ArrayList<>(repos);
    }

    /** Драйверы одного репозитория: свежий кэш, иначе сеть; при ошибке сети — устаревший кэш. */
    public void searchDrivers(String repo, DriverSearchCallback callback) {
        executor.execute(() -> {
            if (!isNetworkAvailable()) {
                callback.onError("Нет доступа к интернету");
                return;
            }
            try {
                callback.onDriversFound(searchRepo(repo));
            } catch (Exception e) {
                Log.w(TAG, "Ошибка при загрузке из репозитория " + repo + ": " + e.getMessage());
                callback.onError("Ошибка загрузки: " + e.getMessage());
            }
        });
    }

    /** Все репозитории параллельно (порядок результата — как в getRepositories()). */
    public void searchDrivers(DriverSearchCallback callback) {
        executor.execute(() -> {
            if (!isNetworkAvailable()) {
                callback.onError("Нет доступа к интернету");
                return;
            }

            List<String> repos = getRepositories();
            Map<String, List<DriverInfo>> byRepo = new ConcurrentHashMap<>();
            CountDownLatch latch = new CountDownLatch(repos.size());

            for (String repo : repos) {
                executor.execute(() -> {
                    try {
                        byRepo.put(repo, searchRepo(repo));
                    } catch (Exception e) {
                        Log.w(TAG, "Ошибка при загрузке из репозитория " + repo + ": " + e.getMessage());
                    } finally {
                        latch.countDown();
                    }
                });
            }

            try {
                latch.await(25, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }

            List<DriverInfo> allDrivers = new ArrayList<>();
            for (String repo : repos) {
                List<DriverInfo> repoDrivers = byRepo.get(repo);
                if (repoDrivers != null) allDrivers.addAll(repoDrivers);
            }

            Log.d(TAG, "Всего загружено драйверов: " + allDrivers.size());
            if (allDrivers.isEmpty()) {
                callback.onError("Не удалось загрузить драйверы. Проверьте подключение к интернету.");
            } else {
                callback.onDriversFound(allDrivers);
            }
        });
    }

    /** Свежий кэш репозитория или null. Читать с фонового потока. */
    public List<DriverInfo> getCachedDrivers(String repo) {
        return readCache(repo, CACHE_TTL_MS);
    }

    public void clearCache() {
        File dir = new File(context.getFilesDir(), CACHE_DIR);
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) f.delete();
    }

    private List<DriverInfo> searchRepo(String repo) throws IOException {
        List<DriverInfo> cached = readCache(repo, CACHE_TTL_MS);
        if (cached != null) return cached;

        try {
            List<DriverInfo> fresh = fetchDriversFromRepo(repo);
            writeCache(repo, fresh);
            return fresh;
        } catch (IOException e) {
            List<DriverInfo> stale = readCache(repo, Long.MAX_VALUE);
            if (stale != null) return stale;
            throw e;
        }
    }

    private List<DriverInfo> fetchDriversFromRepo(String repo) throws IOException {
        IOException lastException = null;

        for (String mirror : GITHUB_MIRRORS) {
            try {
                List<DriverInfo> drivers = new ArrayList<>();
                for (int page = 1; page <= MAX_RELEASE_PAGES; page++) {
                    String url = mirror + repo + "/releases?per_page=" + RELEASES_PER_PAGE + "&page=" + page;
                    Log.d(TAG, "Попытка загрузки из: " + url);

                    JSONArray releases = new JSONArray(httpGet(url));
                    drivers.addAll(parseReleases(releases, repo));
                    if (releases.length() < RELEASES_PER_PAGE) break;
                }
                Log.d(TAG, "Успешно загружено из " + mirror);
                return drivers;
            } catch (Exception e) {
                Log.w(TAG, "Не удалось загрузить из " + mirror + ": " + e.getMessage());
                lastException = e instanceof IOException ? (IOException) e : new IOException(e);
            }
        }

        if (lastException != null) throw lastException;
        return new ArrayList<>();
    }

    private String httpGet(String url) throws IOException {
        Request request = new Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github.v3+json")
            .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP error code: " + response.code());
            if (response.body() == null) throw new IOException("Empty response");
            return response.body().string();
        }
    }

    private List<DriverInfo> parseReleases(JSONArray releases, String repo) throws JSONException {
        List<DriverInfo> drivers = new ArrayList<>();
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.getJSONObject(i);
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue;

            String tagName = release.getString("tag_name");
            String name = release.optString("name", tagName);
            String description = release.optString("body", "");
            String publishedAt = release.optString("published_at", "");

            JSONArray assets = release.getJSONArray("assets");
            for (int j = 0; j < assets.length(); j++) {
                JSONObject asset = assets.getJSONObject(j);
                String fileName = asset.getString("name");
                if (!fileName.toLowerCase().endsWith(".zip")) continue;

                DriverInfo driver = new DriverInfo(
                    parseDriverNameFromFile(fileName, name),
                    tagName,
                    asset.getString("browser_download_url"),
                    getRepoDisplayName(repo)
                );
                driver.description = description;
                driver.size = asset.optLong("size", 0);
                driver.publishedAt = publishedAt;
                drivers.add(driver);
            }
        }
        return drivers;
    }

    private File cacheFile(String repo) {
        return new File(new File(context.getFilesDir(), CACHE_DIR), repo.replace('/', '_') + ".json");
    }

    private List<DriverInfo> readCache(String repo, long ttlMs) {
        File file = cacheFile(repo);
        if (!file.exists()) return null;
        long age = System.currentTimeMillis() - file.lastModified();
        if (age < 0 || age > ttlMs) return null;

        try {
            JSONArray arr = new JSONObject(FileUtils.readString(file)).getJSONArray("drivers");
            List<DriverInfo> drivers = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                DriverInfo driver = new DriverInfo(
                    o.optString("name"),
                    o.optString("version"),
                    o.optString("downloadUrl"),
                    o.optString("repoName")
                );
                driver.description = o.optString("description", "");
                driver.size = o.optLong("size", 0);
                driver.publishedAt = o.optString("publishedAt", "");
                drivers.add(driver);
            }
            return drivers;
        } catch (Exception e) {
            Log.w(TAG, "Битый кэш репозитория " + repo + ": " + e.getMessage());
            return null;
        }
    }

    private void writeCache(String repo, List<DriverInfo> drivers) {
        try {
            File dir = new File(context.getFilesDir(), CACHE_DIR);
            if (!dir.exists() && !dir.mkdirs()) return;

            JSONArray arr = new JSONArray();
            for (DriverInfo d : drivers) {
                JSONObject o = new JSONObject();
                o.put("name", d.name);
                o.put("version", d.version);
                o.put("downloadUrl", d.downloadUrl);
                o.put("repoName", d.repoName);
                o.put("description", d.description);
                o.put("size", d.size);
                o.put("publishedAt", d.publishedAt);
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("drivers", arr);
            FileUtils.writeString(cacheFile(repo), root.toString());
        } catch (Exception e) {
            Log.w(TAG, "Не удалось записать кэш репозитория " + repo + ": " + e.getMessage());
        }
    }

    public void downloadDriver(DriverInfo driverInfo, DriverDownloadCallback callback) {
        executor.execute(() -> {
            try {
                Log.d(TAG, "Начинается загрузка драйвера: " + driverInfo.name);
                
                String[] downloadMirrors = {
                    driverInfo.downloadUrl,
                    "https://ghproxy.com/" + driverInfo.downloadUrl,
                    "https://mirror.ghproxy.com/" + driverInfo.downloadUrl
                };
                
                Exception lastException = null;
                for (String downloadUrl : downloadMirrors) {
                    try {
                        Log.d(TAG, "Попытка скачивания с: " + downloadUrl);
                        
                        URL url = new URL(downloadUrl);
                        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                        connection.setRequestMethod("GET");
                        connection.setConnectTimeout(30000);
                        connection.setReadTimeout(30000);
                        connection.setInstanceFollowRedirects(true);
                        
                        int responseCode = connection.getResponseCode();
                        if (responseCode != 200 && responseCode != 302) {
                            Log.w(TAG, "HTTP error code: " + responseCode + " для " + downloadUrl);
                            connection.disconnect();
                            continue;
                        }
                        
                        int contentLength = connection.getContentLength();
                        InputStream inputStream = connection.getInputStream();
                        
                        File tempDir = new File(context.getCacheDir(), "driver_downloads");
                        if (!tempDir.exists()) {
                            tempDir.mkdirs();
                        }
                        
                        String fileName = driverInfo.name.replaceAll("[^a-zA-Z0-9.-]", "_") + ".zip";
                        File tempFile = new File(tempDir, fileName);
                        
                        FileOutputStream outputStream = new FileOutputStream(tempFile);
                        
                        byte[] buffer = new byte[8192];
                        int bytesRead;
                        int totalBytesRead = 0;
                        
                        while ((bytesRead = inputStream.read(buffer)) != -1) {
                            outputStream.write(buffer, 0, bytesRead);
                            totalBytesRead += bytesRead;
                            
                            if (contentLength > 0) {
                                int progress = (int) ((totalBytesRead * 100L) / contentLength);
                                callback.onProgress(progress);
                            }
                        }
                        
                        outputStream.close();
                        inputStream.close();
                        connection.disconnect();
                        
                        Log.d(TAG, "Драйвер успешно загружен с: " + downloadUrl);
                        callback.onComplete(Uri.fromFile(tempFile));
                        return;
                        
                    } catch (Exception e) {
                        Log.w(TAG, "Ошибка при скачивании с " + downloadUrl + ": " + e.getMessage());
                        lastException = e;
                    }
                }
                
                Log.e(TAG, "Не удалось скачать драйвер ни с одного зеркала");
                callback.onError("Не удалось скачать драйвер. Попробуйте позже.");
                
            } catch (Exception e) {
                Log.e(TAG, "Критическая ошибка загрузки", e);
                callback.onError("Ошибка загрузки: " + e.getMessage());
            }
        });
    }
    
    private boolean isNetworkAvailable() {
        ConnectivityManager connectivityManager = 
            (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        
        if (connectivityManager == null) return false;
        
        Network activeNetwork = connectivityManager.getActiveNetwork();
        if (activeNetwork == null) return false;
        
        NetworkCapabilities networkCapabilities = connectivityManager.getNetworkCapabilities(activeNetwork);
        return networkCapabilities != null && 
               networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
    
    public String getRepoDisplayName(String repo) {
        // Проверяем пользовательские имена
        String customName = getCustomRepositoryName(repo);
        if (customName != null && !customName.isEmpty()) {
            return customName;
        }
        
        // Стандартные имена
        switch (repo) {
            case "MrPurple666/purple-turnip":
                return "Mr. Purple Turnip";
            case "crueter/GameHub-8Elite-Drivers":
                return "GameHub Adreno 8xx";
            case "K11MCH1/AdrenoToolsDrivers":
                return "KIMCHI Turnip";
            case "Weab-chan/freedreno_turnip-CI":
                return "Weab-Chan Freedreno";
            case "StevenMXZ/Adreno-Tools-Drivers":
                return "StevenMXZ Adreno Drivers";
            default:
                return repo;
        }
    }
    
    // Методы для работы с пользовательскими репозиториями
    
    public void addCustomRepository(String repoUrl, String repoName) {
        // Нормализуем URL репозитория
        String normalizedUrl = normalizeRepoUrl(repoUrl);
        
        Set<String> repos = prefs.getStringSet(PREFS_CUSTOM_REPOS, new HashSet<>());
        Set<String> reposCopy = new HashSet<>(repos);
        reposCopy.add(normalizedUrl);
        
        prefs.edit()
            .putStringSet(PREFS_CUSTOM_REPOS, reposCopy)
            .putString(PREFS_CUSTOM_REPO_NAMES + "_" + normalizedUrl, repoName)
            .apply();
        
        Log.d(TAG, "Добавлен пользовательский репозиторий: " + normalizedUrl + " (" + repoName + ")");
    }
    
    public void removeCustomRepository(String repoUrl) {
        String normalizedUrl = normalizeRepoUrl(repoUrl);
        
        Set<String> repos = prefs.getStringSet(PREFS_CUSTOM_REPOS, new HashSet<>());
        Set<String> reposCopy = new HashSet<>(repos);
        reposCopy.remove(normalizedUrl);
        
        prefs.edit()
            .putStringSet(PREFS_CUSTOM_REPOS, reposCopy)
            .remove(PREFS_CUSTOM_REPO_NAMES + "_" + normalizedUrl)
            .apply();
        
        Log.d(TAG, "Удален пользовательский репозиторий: " + normalizedUrl);
    }
    
    public List<String> getCustomRepositories() {
        Set<String> repos = prefs.getStringSet(PREFS_CUSTOM_REPOS, new HashSet<>());
        return new ArrayList<>(repos);
    }
    
    public String getCustomRepositoryName(String repoUrl) {
        String normalizedUrl = normalizeRepoUrl(repoUrl);
        return prefs.getString(PREFS_CUSTOM_REPO_NAMES + "_" + normalizedUrl, null);
    }
    
    private String normalizeRepoUrl(String url) {
        // Убираем протокол и www
        String normalized = url.replaceAll("^(https?://)?(www\\.)?github\\.com/", "");
        // Убираем завершающий слэш
        normalized = normalized.replaceAll("/$", "");
        return normalized;
    }
    
    private String parseDriverNameFromFile(String fileName, String baseName) {
        String nameWithoutExt = fileName.replaceAll("\\.zip$", "");
        String[] parts = nameWithoutExt.split("_");
        
        if (parts.length > 1) {
            String lastPart = parts[parts.length - 1];
            
            if (lastPart.matches("(?i)(Gmem|Sysmem|Freedreno|Mesa|Zink).*")) {
                return baseName + " (" + lastPart + ")";
            }
        }
        
        return baseName;
    }
    
    public void shutdown() {
        executor.shutdown();
    }
}