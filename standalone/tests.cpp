#define MODORBIT_TEST
#include "launcher.cpp"
#include <fstream>
#include <iostream>

using namespace orbit;
using Buffer = std::vector<std::uint8_t>;

void Check(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

template<typename Func> void Reject(Func action, const char* message) {
    try { action(); }
    catch (const std::exception&) { return; }
    throw std::runtime_error(message);
}

void Number(Buffer& bytes, std::uint32_t number) {
    for (int shift = 0; shift < 32; shift += 8) bytes.push_back(static_cast<std::uint8_t>(number >> shift));
}

Buffer Sample(std::initializer_list<std::string_view> extra = {}) {
    Buffer bytes(Magic.begin(), Magic.end());
    Number(bytes, 3 + static_cast<std::uint32_t>(extra.size()));
    auto entry = [&](std::string_view name) {
        Number(bytes, static_cast<std::uint32_t>(name.size()));
        Number(bytes, 1);
        Number(bytes, 1);
        bytes.insert(bytes.end(), name.begin(), name.end());
        bytes.push_back(42);
    };
    entry("ModOrbit/ModOrbit.exe");
    entry("ModOrbit/app/ModOrbit.jar");
    entry("ModOrbit/runtime/bin/server/jvm.dll");
    for (auto name : extra) entry(name);
    return bytes;
}

Buffer Read(const std::filesystem::path& path) {
    std::ifstream file(path, std::ios::binary);
    if (!file) throw std::runtime_error("Missing test input");
    return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}

std::string Hex(Bytes bytes) {
    std::string result;
    for (auto byte : bytes) {
        result += "0123456789abcdef"[byte >> 4];
        result += "0123456789abcdef"[byte & 15];
    }
    return result;
}

int main(int argc, char** argv) {
    try {
        Check(argc == 3, "Supply package check sums and a junction fixture");
        const auto attributes = GetFileAttributesW(std::filesystem::path(argv[2]).c_str());
        Check(attributes != INVALID_FILE_ATTRIBUTES && (attributes & FILE_ATTRIBUTE_REPARSE_POINT),
            "Expected a real Windows junction fixture");
        Reject([&] { PinDirectory(argv[2]); }, "Accepted a Windows junction");
        Reject([] { auto b = Sample(); b.pop_back(); Parse(b); }, "Accepted truncated packet");
        Reject([] { auto b = Sample(); b.push_back(0); Parse(b); }, "Accepted trailing bytes");
        Reject([] { auto b = Sample(); b[8] = 0xff; b[9] = 0xff; Parse(b); }, "Accepted excessive file count");
        Reject([] { auto b = Sample(); b[19] = 0xff; Parse(b); }, "Accepted excessive unpacked size");
        Reject([] { auto b = Sample(); b[20] = 2; Parse(b); }, "Accepted compressed length greater than original");
        for (auto path : {"../outside", "ModOrbit/../outside", "ModOrbit/a/../../x", "C:/outside",
                "/outside", "ModOrbit/a\\..\\outside", "ModOrbit/bin/a.dll:stream", "ModOrbit/a.", "ModOrbit/a ",
                "ModOrbit//x", "ModOrbit/NUL.txt", "ModOrbit/COM1.dll", "ModOrbit/CON",
                "ModOrbit/MODORBIT.exe", "ModOrbit/APP/duplicate.txt", "ModOrbit/app",
                "ModOrbit/ModOrbit.exe/x"}) {
            Reject([&] { Parse(Sample({path})); }, "Accepted unsafe or conflicting path");
        }
        auto sample = Sample();
        auto digest = Hash(sample);
        sample.back() ^= 0x01;
        Reject([&] { Verify(sample, digest); }, "Accepted modified package data");
        std::filesystem::path first, second;
        {
            auto fixture = Sample();
            const auto entries = Parse(fixture);
            Extraction one(entries), two(entries);
            one.create();
            two.create();
            first = one.root();
            second = two.root();
            Check(first != second, "Temp extraction was shared across invocations");
            Decompressor unpack;
            unpack.extract(entries.front(), one);
            Reject([&] { unpack.extract(entries.front(), one); }, "Overwrote a file");
            Check(Read(first / "ModOrbit/ModOrbit.exe") == Buffer{42}, "Changed existing file");
            auto preexisting = second / "ModOrbit";
            Check(std::filesystem::create_directory(preexisting), "Fixture directory was not created");
            Reject([&] { unpack.extract(entries.front(), two); }, "Used a preexisting directory");
            Check(std::filesystem::is_empty(preexisting), "Wrote into a preexisting directory");
            std::filesystem::remove(preexisting);
            Check(!std::filesystem::exists(second / "ModOrbit"), "Fixture directory was not cleaned up");
        }
        Check(!std::filesystem::exists(first) && !std::filesystem::exists(second), "Failed extraction left owned files");
        const auto payload = Resource(101);
        Verify(payload, Resource(102));
        const auto entries = Parse(payload);
        {
            Extraction extraction(entries);
            extraction.create();
            first = extraction.root();
            Decompressor unpack;
            for (const auto& file : entries) unpack.extract(file, extraction);
            std::ifstream expected(argv[1]);
            Check(bool(expected), "Cannot open tested ZIP checksum manifest");
            std::string sum, path;
            std::size_t checked = 0;
            while (expected >> sum >> path) {
                Check(Hex(Hash(Read(first / path))) == sum, "Extracted file differs from the tested ZIP");
                ++checked;
            }
            Check(checked == entries.size(), "Checksum manifest does not cover every extracted file");
        }
        Check(!std::filesystem::exists(first), "Full extraction left owned files");
        Check(Quote(L"with space") == L"\"with space\"" && Quote(L"C:\\trail\\") == L"\"C:\\trail\\\\\"" &&
            Quote(L"a\"b") == L"\"a\\\"b\"", "Windows argument quoting failed");
        std::cout << "PASS payload integrity, malicious paths and collisions, isolated extraction, "
                  << entries.size() << " matching ZIP files, junction rejection, cleanup and argument quoting\n";
        return 0;
    } catch (const std::exception& e) {
        std::cerr << "FAIL " << e.what() << '\n';
        return 1;
    }
}
