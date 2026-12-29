// Link with the host replay's rime-static and its dependencies. Pass a fresh directory as argv[1].
#include "../portable_user_db.h"
#include <filesystem>
#include <fstream>
#include <iostream>

int main(int argc, char** argv) {
    using namespace cyime::portable;
    if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
    const std::string root = argv[1];
    const std::string header = "# Rime user dictionary\n#@/db_name\tcyime\n#@/db_type\tuserdb\n#@/tick\t20\n";
    const std::string desktop = header + "dong jing \t东京\tc=13 d=1 t=18\nji \t𠮷\tc=-3 d=1 t=18\n";
    const std::string local = header + "ben di \t本地\tc=7 d=3 t=20\n";
    std::string first, second;
    if (!Merge(root, "rime_ice", local) || !Merge(root, "rime_ice", desktop) ||
        !Read(root, "rime_ice", "cyime", 4096, &first) ||
        !Merge(root, "rime_ice", desktop) || !Read(root, "rime_ice", "cyime", 4096, &second)) return 2;
    if (first != second || first.find(header) != 0 || first.find("东京\tc=13 ") == std::string::npos ||
        first.find("𠮷\tc=-3 ") == std::string::npos || first.find("本地\tc=7 ") == std::string::npos) return 3;
    if (Read(root, "rime_ice", "cyime", 10, &second) ||
        Merge(root, "rime_ice", header + "test \t测试\tc=1 d=1 t=1\nbad\n") ||
        !Read(root, "rime_ice", "cyime", 4096, &second) || first != second) return 4;
    // Desktop Rime's native TSV reader must accept the exported text without rewriting the header.
    const auto file = rime::path(root) / "cyime.userdb.txt";
    std::ofstream(file, std::ios::binary) << first;
    rime::LevelDb dest(rime::path(root) / "cyime.userdb", "cyime", "userdb");
    std::string picked;
    if (!dest.Open() || !dest.Restore(file) || rime::UserDbHelper(&dest).GetDbName() != "cyime" ||
        !dest.Fetch("dong jing \t东京", &picked) || picked.find("c=13 ") != 0) return 5;
    const auto backup = rime::path(root) / "native.userdb.txt";
    if (!dest.Backup(backup)) return 6;
    std::ifstream in(backup, std::ios::binary);
    const std::string native{std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>()};
    if (native.empty() || !Merge(root, "rime_ice", native) ||
        !Read(root, "rime_ice", "cyime", 4096, &second) || first != second) return 7;
    // What was typed after which characters travels too, merged word by word; the picks stay as they were.
    const std::string place = "#@/x/2没有\t";
    if (!Merge(root, "rime_ice", header + place + "5\x1f意义\x1f""3\n") ||
        !Merge(root, "rime_ice", header + place + "9\x1f异议\x1f""2\x1f意义\x1f""1\nben di \t本地\tc=7 d=3 t=20\n") ||
        !Read(root, "rime_ice", "cyime", 4096, &second)) return 8;
    if (second.find(place + "9\x1f意义\x1f""3\x1f异议\x1f""2\n") == std::string::npos ||
        second.find(first) != 0) { std::cerr << second; return 9; }
    if (!Merge(root, "other", second) || !Read(root, "other", "cyime", 4096, &picked) ||
        picked.find(place) == std::string::npos) return 10;
    // Too long for the limit: the picks go, not the places.
    if (!Read(root, "rime_ice", "cyime", first.size() + 5, &second) || second != first) return 11;
    std::cout << first;
    return 0;
}
