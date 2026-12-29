// user.yaml（方案里的开关、上次的方案）全进程共用一份：几个线程一起读写不丢不崩，存盘时不会只剩半份。
// 2026-12-25 用线程检查器查出：界面线程读写开关、按键线程换方案时抢同一份内存，压着跑三次崩三次（double free）。
#include <atomic>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <memory>
#include <sstream>
#include <string>
#include <thread>
#include <vector>
#include <rime/config.h>
#include <rime/config/config_component.h>
#include <rime/deployer.h>
#include <rime/service.h>

namespace fs = std::filesystem;
static int failures = 0;

static void Expect(bool ok, const char* what) {
  if (!ok) {
    std::fprintf(stderr, "FAIL: %s\n", what);
    ++failures;
  }
}

static std::string Read(const fs::path& file) {
  std::ifstream in(file);
  std::stringstream text;
  text << in.rdbuf();
  return text.str();
}

int main() {
  const auto dir = fs::temp_directory_path() / "cyime_shared_config_test";
  fs::remove_all(dir);
  fs::create_directories(dir);
  rime::Service::instance().deployer().user_data_dir = rime::path(dir.string());
  // 和 core_module.cc 登记的 user_config 一样。
  rime::ConfigComponent<rime::ConfigLoader, rime::UserConfigResourceProvider> component(
      [](rime::ConfigLoader* loader) { loader->set_auto_save(true); });
  using Holder = std::unique_ptr<rime::Config>;
  const auto file = dir / "user.yaml", beside = dir / "user.yaml.saving";

  {
    Holder session(component.Create("user")), app(component.Create("user"));
    app->SetBool("var/option/first", true);
    Expect(app->Save(), "有改动时存盘");
    Expect(Read(file).find("first: true") != std::string::npos, "会话还拿着它时也写进了盘");
    Expect(!fs::exists(beside), "临时文件换过去了");
    Expect(!app->Save(), "没有改动不再写");
    bool value = false;
    Expect(session->GetBool("var/option/first", &value) && value, "会话看得到新的");

    // 写不出去（盘满、不让写）：原来的文件一个字节不动，下次还会再写。
    fs::create_directory(beside);
    std::ofstream(beside / "in the way") << "x";
    const std::string kept = Read(file);
    app->SetBool("var/option/second", true);
    Expect(!app->Save(), "写不出去时如实说没存上");
    Expect(Read(file) == kept, "写不出去时原来的文件还在");
    fs::remove_all(beside);
    Expect(app->Save(), "能写以后补上");
    Expect(Read(file).find("second: true") != std::string::npos, "补上的写进了盘");
  }

  // 三个线程各写各的，一个线程照换方案那样写，一个线程一直读盘；没有别人一直拿着，所以那份配置会反复放掉、重读。
  constexpr int kWriters = 3, kEach = 150;
  std::atomic<int> running{kWriters}, unread{0}, torn{0};
  std::vector<std::thread> threads;
  for (int w = 0; w < kWriters; ++w)
    threads.emplace_back([&, w] {
      for (int i = 0; i < kEach; ++i) {
        const std::string key = "var/option/w" + std::to_string(w) + "_" + std::to_string(i);
        Holder config(component.Create("user"));
        config->SetBool(key, true);
        config->Save();
        bool value = false;
        if (!config->GetBool(key, &value) || !value) ++unread;
      }
      --running;
    });
  threads.emplace_back([&] {
    for (int i = 0; running > 0; ++i) {
      Holder config(component.Create("user"));
      config->SetString("var/previously_selected_schema", i % 2 ? "t9_pinyin" : "rime_ice");
      config->SetInt("var/schema_access_time/t9_pinyin", i);
      config->Save();
      rime::string schema;
      if (!config->GetString("var/previously_selected_schema", &schema) || schema.empty()) ++unread;
    }
  });
  threads.emplace_back([&] {
    while (running > 0)
      if (Read(file).find("first: true") == std::string::npos) ++torn;
  });
  for (auto& thread : threads) thread.join();
  Expect(unread == 0, "自己刚写的当场读得到");
  Expect(torn == 0, "盘上的文件随时读都是整份的");
  const std::string disk = Read(file);
  int lost = 0;
  for (int w = 0; w < kWriters; ++w)
    for (int i = 0; i < kEach; ++i)
      if (disk.find("w" + std::to_string(w) + "_" + std::to_string(i) + ": true") == std::string::npos) ++lost;
  Expect(lost == 0, "几个线程一起写，谁的都没丢");
  if (lost) std::fprintf(stderr, "丢了 %d 个\n", lost);

  fs::remove_all(dir);
  if (!failures) std::puts("shared_config_test OK");
  return failures ? 1 : 0;
}
