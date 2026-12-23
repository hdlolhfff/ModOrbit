#define NOMINMAX
#include <windows.h>
#include <bcrypt.h>
#include <compressapi.h>
#include <sddl.h>
#include <shellapi.h>
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <filesystem>
#include <limits>
#include <map>
#include <memory>
#include <set>
#include <span>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace orbit {
using Bytes = std::span<const std::uint8_t>;
using Digest = std::array<std::uint8_t, 32>;
constexpr std::size_t MaxFile = 128 * 1024 * 1024;
constexpr std::size_t MaxExpanded = 256 * 1024 * 1024;
constexpr std::string_view Magic = "MORBIT02";

[[noreturn]] void WinError(const char* message) {
    DWORD code = GetLastError();
    throw std::runtime_error(std::string(message) + " (Windows error " + std::to_string(code) + ")");
}

class Handle {
    HANDLE value_ = nullptr;
public:
    explicit Handle(HANDLE value = nullptr) : value_(value) {}
    ~Handle() { close(); }
    Handle(Handle&& other) noexcept : value_(std::exchange(other.value_, nullptr)) {}
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
    Handle& operator=(Handle&& other) noexcept {
        if (this != &other) { close(); value_ = std::exchange(other.value_, nullptr); }
        return *this;
    }
    HANDLE get() const { return value_; }
    void close() { if (value_ && value_ != INVALID_HANDLE_VALUE) CloseHandle(value_); value_ = nullptr; }
};

struct LocalDelete { void operator()(void* p) const { LocalFree(p); } };
using LocalMemory = std::unique_ptr<void, LocalDelete>;

class SystemLibrary {
    HMODULE module_;
public:
    explicit SystemLibrary(const wchar_t* name)
        : module_(LoadLibraryExW(name, nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32)) {
        if (!module_) WinError("A Windows system library is unavailable");
    }
    ~SystemLibrary() { FreeLibrary(module_); }
    SystemLibrary(const SystemLibrary&) = delete;

    template<typename Function> Function symbol(const char* name) const {
        auto address = GetProcAddress(module_, name);
        if (!address) WinError("A Windows system function is unavailable");
        return reinterpret_cast<Function>(address);
    }
};

const SystemLibrary& Crypto() {
    static const SystemLibrary module(L"bcrypt.dll");
    return module;
}

Bytes Resource(int id) {
    auto name = FindResourceW(nullptr, MAKEINTRESOURCEW(id), RT_RCDATA);
    if (!name) WinError("Embedded package resource is missing");
    auto memory = LoadResource(nullptr, name);
    auto bytes = static_cast<const std::uint8_t*>(LockResource(memory));
    auto size = SizeofResource(nullptr, name);
    if (!bytes || !size) throw std::runtime_error("Embedded package resource is unreadable");
    return {bytes, size};
}

Digest Hash(Bytes contents) {
    if (contents.size() > std::numeric_limits<ULONG>::max())
        throw std::runtime_error("File is too large to verify");
    static const auto open = Crypto().symbol<decltype(&BCryptOpenAlgorithmProvider)>("BCryptOpenAlgorithmProvider");
    static const auto hash = Crypto().symbol<decltype(&BCryptHash)>("BCryptHash");
    static const auto close = Crypto().symbol<decltype(&BCryptCloseAlgorithmProvider)>("BCryptCloseAlgorithmProvider");
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    if (open(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, 0) < 0)
        throw std::runtime_error("Windows SHA-256 is unavailable");
    Digest digest{};
    const auto status = hash(algorithm, nullptr, 0, const_cast<PUCHAR>(contents.data()),
        static_cast<ULONG>(contents.size()), digest.data(), static_cast<ULONG>(digest.size()));
    close(algorithm, 0);
    if (status < 0) throw std::runtime_error("Cannot verify SHA-256");
    return digest;
}

void Verify(Bytes contents, Bytes expected) {
    auto actual = Hash(contents);
    if (expected.size() != actual.size() || !std::ranges::equal(actual, expected))
        throw std::runtime_error("Embedded package failed its SHA-256 check");
}

class Reader {
    Bytes remaining_;
public:
    explicit Reader(Bytes bytes) : remaining_(bytes) {}
    Bytes take(std::size_t size) {
        if (size > remaining_.size()) throw std::runtime_error("Truncated embedded package");
        auto bytes = remaining_.first(size);
        remaining_ = remaining_.subspan(size);
        return bytes;
    }
    std::uint32_t number() {
        auto bytes = take(4);
        return std::uint32_t(bytes[0]) | (std::uint32_t(bytes[1]) << 8) |
            (std::uint32_t(bytes[2]) << 16) | (std::uint32_t(bytes[3]) << 24);
    }
    bool empty() const { return remaining_.empty(); }
};

std::string Lower(std::string_view value) {
    std::string key(value);
    for (auto& c : key) if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    return key;
}

bool SafePart(std::string_view value) {
    if (value.empty() || value.size() > 128 || value.back() == '.') return false;
    for (char c : value) {
        if (!(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9') &&
            c != '-' && c != '_' && c != '.' && c != '+') return false;
    }
    const auto name = Lower(value.substr(0, value.find('.')));
    if (name == "con" || name == "nul" || name == "prn" || name == "aux") return false;
    return !(name.size() == 4 && (name.starts_with("com") || name.starts_with("lpt")) &&
        name[3] >= '0' && name[3] <= '9');
}

struct File {
    std::string path;
    std::uint32_t size;
    Bytes stored;
};

std::vector<File> Parse(Bytes payload) {
    Reader reader(payload);
    const auto magic = reader.take(Magic.size());
    if (std::memcmp(magic.data(), Magic.data(), Magic.size()) != 0)
        throw std::runtime_error("Unknown embedded package format");
    const auto count = reader.number();
    if (count == 0 || count > 2048) throw std::runtime_error("Invalid package file count");
    std::map<std::string, std::pair<std::string, bool>> paths;
    std::size_t expanded = 0;
    std::vector<File> files;
    for (std::uint32_t i = 0; i < count; ++i) {
        const auto length = reader.number();
        const auto size = reader.number();
        const auto storedSize = reader.number();
        if (length == 0 || length > 200 || size > MaxFile || storedSize > size || (size && !storedSize) ||
            size > MaxExpanded - expanded)
            throw std::runtime_error("Invalid package entry size");
        expanded += size;
        auto pathBytes = reader.take(length);
        std::string path(reinterpret_cast<const char*>(pathBytes.data()), pathBytes.size());
        if (path != "README.md" && !path.starts_with("ModOrbit/"))
            throw std::runtime_error("Unexpected package location");
        std::size_t start = 0;
        while (true) {
            const auto slash = path.find('/', start);
            if (!SafePart(std::string_view(path).substr(start, slash == std::string::npos ? slash : slash - start)))
                throw std::runtime_error("Unsafe embedded path");
            const bool directory = slash != std::string::npos;
            auto prefix = path.substr(0, slash);
            auto [found, added] = paths.try_emplace(Lower(prefix), prefix, directory);
            if (!added && (!directory || found->second != std::pair(prefix, true)))
                throw std::runtime_error("Duplicate or conflicting embedded path");
            if (!directory) break;
            start = slash + 1;
        }
        files.push_back({std::move(path), size, reader.take(storedSize)});
    }
    if (!reader.empty()) throw std::runtime_error("Unexpected bytes after embedded package");
    for (auto required : {"ModOrbit/ModOrbit.exe", "ModOrbit/app/ModOrbit.jar", "ModOrbit/runtime/bin/server/jvm.dll"}) {
        auto found = paths.find(Lower(required));
        if (found == paths.end() || found->second != std::pair(std::string(required), false))
            throw std::runtime_error("Embedded package is missing the launcher or its runtime");
    }
    return files;
}

std::wstring UniqueName() {
    std::array<BYTE, 16> random{};
    static const auto randomBytes = Crypto().symbol<decltype(&BCryptGenRandom)>("BCryptGenRandom");
    if (randomBytes(nullptr, random.data(), static_cast<ULONG>(random.size()), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0)
        throw std::runtime_error("Cannot generate a temporary folder name");
    const wchar_t hex[] = L"0123456789abcdef";
    std::wstring name = L"ModOrbit-";
    for (auto n : random) { name += hex[n >> 4]; name += hex[n & 15]; }
    return name;
}

LocalMemory PrivatePermissions() {
    HANDLE raw = nullptr;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &raw)) WinError("Cannot read the Windows account");
    Handle token(raw);
    DWORD size = 0;
    GetTokenInformation(token.get(), TokenUser, nullptr, 0, &size);
    if (!size) WinError("Cannot size the Windows account record");
    std::vector<std::uint8_t> buffer(size);
    if (!GetTokenInformation(token.get(), TokenUser, buffer.data(), size, &size))
        WinError("Cannot read the Windows account record");
    LPWSTR sid = nullptr;
    if (!ConvertSidToStringSidW(reinterpret_cast<TOKEN_USER*>(buffer.data())->User.Sid, &sid))
        WinError("Cannot identify the Windows account");
    LocalMemory sidOwner(sid);
    std::wstring acl = L"D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;" + std::wstring(sid) + L")";
    PSECURITY_DESCRIPTOR permissions = nullptr;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(acl.c_str(), SDDL_REVISION_1, &permissions, nullptr))
        WinError("Cannot prepare private temporary folder permissions");
    return LocalMemory(permissions);
}

Handle PinDirectory(const std::filesystem::path& path) {
    Handle handle(CreateFileW(path.c_str(), FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr,
        OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
    if (handle.get() == INVALID_HANDLE_VALUE) WinError("Cannot open the temporary directory");
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(handle.get(), &info)) WinError("Cannot verify the temporary directory");
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) || !(info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY))
        throw std::runtime_error("Temporary extraction directory is redirected or invalid");
    return handle;
}

class Extraction {
    using Path = std::filesystem::path;
    Handle base_;
    std::vector<std::pair<Path, Handle>> directories_;
    std::set<std::wstring> created_;
    std::vector<Path> files_;
    Path root_;
    std::size_t longestPath_;
public:
    explicit Extraction(const std::vector<File>& files) : longestPath_(0) {
        files_.reserve(files.size());
        directories_.reserve(files.size() * 2);
        for (const auto& file : files) longestPath_ = std::max(longestPath_, file.path.size());
    }

    void create() {
        const auto base = std::filesystem::canonical(std::filesystem::temp_directory_path());
        base_ = PinDirectory(base);
        wchar_t volume[MAX_PATH]{};
        DWORD flags = 0;
        if (!GetVolumePathNameW(base.c_str(), volume, MAX_PATH) ||
            !GetVolumeInformationW(volume, nullptr, 0, nullptr, nullptr, &flags, nullptr, 0))
            WinError("Cannot verify the temporary volume");
        if (!(flags & FILE_PERSISTENT_ACLS)) throw std::runtime_error("The temporary drive does not support private file permissions");
        auto security = PrivatePermissions();
        SECURITY_ATTRIBUTES attributes{sizeof(attributes), security.get(), FALSE};
        for (int attempt = 0; attempt < 8; ++attempt) {
            const auto candidate = base / UniqueName();
            if (candidate.native().size() + 1 + longestPath_ >= MAX_PATH)
                throw std::runtime_error("The Windows temporary path is too long for the bundled launcher");
            if (CreateDirectoryW(candidate.c_str(), &attributes)) {
                root_ = candidate;
                directories_.emplace_back(root_, Handle{});
                directories_.back().second = PinDirectory(root_);
                return;
            }
            if (GetLastError() != ERROR_ALREADY_EXISTS) WinError("Cannot create a private temporary folder");
        }
        throw std::runtime_error("Could not reserve a unique temporary folder");
    }

    const Path& root() const { return root_; }

    void write(const File& file, Bytes bytes) {
        auto destination = root_;
        std::size_t start = 0;
        while (true) {
            auto slash = file.path.find('/', start);
            auto part = file.path.substr(start, slash == std::string::npos ? slash : slash - start);
            destination /= std::wstring(part.begin(), part.end());
            if (destination.native().size() >= MAX_PATH) throw std::runtime_error("An embedded file path is too long");
            if (slash == std::string::npos) break;
            if (!created_.contains(destination.native())) {
                if (!CreateDirectoryW(destination.c_str(), nullptr)) WinError("Cannot create a fresh extraction subdirectory");
                directories_.emplace_back(destination, Handle{});
                directories_.back().second = PinDirectory(destination);
                created_.insert(destination.native());
            }
            start = slash + 1;
        }
        Handle handle(CreateFileW(destination.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW,
            FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
        if (handle.get() == INVALID_HANDLE_VALUE) WinError("Cannot create a fresh extracted file");
        files_.push_back(destination);
        if (!bytes.empty()) {
            DWORD written = 0;
            if (!WriteFile(handle.get(), bytes.data(), static_cast<DWORD>(bytes.size()), &written, nullptr) ||
                written != bytes.size())
                WinError("Cannot write the embedded file");
        }
    }

    ~Extraction() {
        // Only remove paths this instance created. Never recursively walk the temp directory.
        for (auto file = files_.rbegin(); file != files_.rend(); ++file) DeleteFileW(file->c_str());
        for (auto dir = directories_.rbegin(); dir != directories_.rend(); ++dir) {
            dir->second.close();
            RemoveDirectoryW(dir->first.c_str());
        }
    }
};

class Decompressor {
    SystemLibrary cabinet_{L"cabinet.dll"};
    DECOMPRESSOR_HANDLE handle_ = nullptr;
    decltype(&Decompress) decompress_ = cabinet_.symbol<decltype(&Decompress)>("Decompress");
    decltype(&CloseDecompressor) close_ = cabinet_.symbol<decltype(&CloseDecompressor)>("CloseDecompressor");
public:
    Decompressor() {
        auto create = cabinet_.symbol<decltype(&CreateDecompressor)>("CreateDecompressor");
        if (!create(COMPRESS_ALGORITHM_XPRESS_HUFF, nullptr, &handle_))
            WinError("Cannot initialize Windows decompression");
    }
    ~Decompressor() { close_(handle_); }
    Decompressor(const Decompressor&) = delete;

    void extract(const File& file, Extraction& destination) const {
        if (file.size == file.stored.size()) {
            destination.write(file, file.stored);
            return;
        }
        std::vector<std::uint8_t> bytes(file.size);
        SIZE_T size = 0;
        if (!decompress_(handle_, const_cast<PUCHAR>(file.stored.data()), file.stored.size(), bytes.data(), bytes.size(), &size) ||
            size != bytes.size())
            throw std::runtime_error("Cannot decompress an embedded file");
        destination.write(file, bytes);
    }
};

std::wstring Quote(std::wstring_view arg) {
    std::wstring result = L"\"";
    std::size_t slashes = 0;
    for (auto c : arg) {
        if (c == L'\\') { ++slashes; continue; }
        result.append(c == L'"' ? slashes * 2 + 1 : slashes, L'\\');
        result += c;
        slashes = 0;
    }
    result.append(slashes * 2, L'\\');
    return result + L"\"";
}

DWORD RunApp(const std::filesystem::path& root) {
    const auto folder = root / L"ModOrbit";
    const auto app = folder / L"ModOrbit.exe";
    int argc = 0;
    auto argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (!argv) WinError("Cannot read launcher arguments");
    LocalMemory argumentOwner(argv);
    auto command = Quote(app.native());
    for (int i = 1; i < argc; ++i) command += L" " + Quote(argv[i]);
    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    PROCESS_INFORMATION process{};
    if (!CreateProcessW(app.c_str(), command.data(), nullptr, nullptr, FALSE, 0, nullptr,
            folder.c_str(), &startup, &process)) WinError("Cannot start the bundled ModOrbit launcher");
    Handle child(process.hProcess), thread(process.hThread);
    if (WaitForSingleObject(child.get(), INFINITE) != WAIT_OBJECT_0) WinError("Cannot wait for ModOrbit");
    DWORD status = 1;
    if (!GetExitCodeProcess(child.get(), &status)) WinError("Cannot read ModOrbit's exit status");
    return status;
}
} // namespace orbit

#ifndef MODORBIT_TEST
int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
    try {
        const auto payload = orbit::Resource(101);
        orbit::Verify(payload, orbit::Resource(102));
        const auto files = orbit::Parse(payload);
        orbit::Extraction extracted(files);
        extracted.create();
        orbit::Decompressor decompressor;
        for (const auto& file : files) decompressor.extract(file, extracted);
        return static_cast<int>(orbit::RunApp(extracted.root()));
    } catch (const std::exception& error) {
        MessageBoxA(nullptr, error.what(), "ModOrbit portable launcher", MB_OK | MB_ICONERROR);
        return 1;
    }
}
#endif
