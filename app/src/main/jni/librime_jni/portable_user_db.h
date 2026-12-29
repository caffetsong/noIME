#pragma once

#include <rime/dict/level_db.h>
#include <rime/dict/user_db.h>
#include <string>

namespace cyime::portable {

// Called with the engine stopped. The fixed Android DB name is independent of both the selected
// keyboard and the snapshot header. Only sync metadata needed by Rime travels with the picks.
inline bool Read(const std::string& root, const std::string& local, const std::string& wire,
                 size_t limit, std::string* text) {
    rime::LevelDb db(rime::path(root) / (local + ".userdb"), local, "userdb");
    if (!db.OpenReadOnly() || !rime::UserDbHelper(&db).IsUserDb() ||
        rime::UserDbHelper(&db).GetDbName() != local) return false;
    std::string tick;
    if (!db.MetaFetch("/tick", &tick)) tick = "0";
    *text = "# Rime user dictionary\n#@/db_name\t" + wire + "\n#@/db_type\tuserdb\n#@/tick\t" + tick + "\n";
    if (text->size() > limit) return false;
    auto cursor = db.QueryAll();
    if (!cursor) return false;
    std::string key, value;
    while (cursor->GetNextRecord(&key, &value)) {
        if (key.size() + value.size() + 2 > limit - text->size()) return false;
        text->append(key).append("\t").append(value).append("\n");
    }
    // What was typed after which characters (learned_context.h), as librime's own snapshots write metadata; readers
    // that do not know it skip the line. The picks above matter more: what does not fit is left out.
    if (auto places = db.QueryMetadata()) {
        while (places->GetNextRecord(&key, &value)) {
            if (key.compare(0, 3, "/x/") != 0) continue;
            if (key.size() + value.size() + 4 > limit - text->size()) break;
            text->append("#@").append(key).append("\t").append(value).append("\n");
        }
    }
    return true;
}

// Use librime's clock/decay and signed commit merge, never the developer tool RestoreExact
// (which erases local-only words). A failed write leaves this dictionary's batch uncommitted.
inline bool Merge(const std::string& root, const std::string& local, const std::string& text) {
    rime::LevelDb db(rime::path(root) / (local + ".userdb"), local, "userdb");
    if (!db.Open() || !rime::UserDbHelper(&db).IsUserDb() ||
        rime::UserDbHelper(&db).GetDbName() != local || !db.BeginTransaction()) return false;
    // This bundled librime leaves its protected counter uninitialized. The counter also controls
    // whether CloseMerge writes the merged tick, so an empty snapshot must start at exactly zero.
    struct Merger final : rime::UserDbMerger {
        explicit Merger(rime::Db* db) : rime::UserDbMerger(db) { merged_entries_ = 0; }
    } merger(&db);
    std::string owner;
    const bool has_owner = db.MetaFetch("/user_id", &owner);
    for (size_t pos = 0; pos < text.size();) {
        const auto end = text.find('\n', pos);
        auto line = text.substr(pos, end == std::string::npos ? end : end - pos);
        pos = end == std::string::npos ? text.size() : end + 1;
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty()) continue;
        if (line.front() == '#') {
            if (line.compare(0, 8, "#@/tick\t") == 0) merger.MetaPut("/tick", line.substr(8));
            const auto split = line.find('\t');
            if (line.compare(0, 5, "#@/x/") == 0 && split != std::string::npos)
                merger.MetaPut(line.substr(2, split - 2), line.substr(split + 1));
            continue;
        }
        const auto tab = line.find('\t');
        const auto last = line.rfind('\t');
        if (!tab || tab == last || tab + 1 == last || last + 1 == line.size()) return false;
        // Match librime's userdb_entry_parser for older snapshots without a trailing code space.
        if (line[tab - 1] != ' ') line.insert(tab, " ");
        const auto split = line.rfind('\t');
        if (!merger.Put(line.substr(0, split), line.substr(split + 1))) return false;
    }
    merger.CloseMerge();
    // A settings-only process may never have initialized the deployer's user id.
    if (has_owner && !db.MetaUpdate("/user_id", owner)) return false;
    return db.CommitTransaction();
}

}  // namespace cyime::portable
