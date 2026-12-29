-- 录音转文字插件：录音、音视频解码和离线识别都在宿主里（manifest capabilities.transcribe），
-- 脚本只当开关，读不到录音和文字。停用或卸载就收起入口，已有的记录留在手机上。

local plugin = {}

function plugin.getSettingsSchema()
  return {}
end

return plugin
