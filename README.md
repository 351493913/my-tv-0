# 我的電視·〇

電視視頻播放軟件，可以自定義視頻源。

[my-tv-0](https://github.com/351493913/my-tv-0)

## 使用

* 遙控器中鍵/觸屏單擊打開視頻列表
* 遙控器右鍵/觸屏雙擊打開配置
* 遙控器左鍵/觸屏長按打開節目單
* 遙控器返回鍵關閉視頻列表/配置
* 在聚焦視頻標題的時候，右鍵收藏/取消收藏
* 打開配置后，選擇遠程配置，掃描二維碼可以配置視頻源等。也可以直接遠程配置地址 http://0.0.0.0:34567
* 如果視頻源地址已配置，並且打開了“應用啟動后更新視頻源”后，應用啟動后會自動更新視頻源
* 默認遙控器下鍵/觸屏下滑切換到下一個視頻。換台反轉打開後，邏輯相反

## 熱更新

應用每次啟動都會在後台檢查 GitHub 上的 `version.json`。如果發現與當前基礎版本匹配的新補丁，會自動下載並校驗，下一次啟動時直接生效，不需要重新安裝 APK。

熱更新補丁由 `tools/make_hotfix.py` 生成，補丁只支持與 `base_version_code` 相同的 release APK，發佈補丁前請保留同一份 R8 mapping。

## 配置格式

支持 txt、m3u、json 配置格式。詳細格式請參考源碼中的原始說明。

## 下載安裝

[GitHub Releases](https://github.com/351493913/my-tv-0/releases/)

![image](./screenshots/Screenshot_20240810_151748.png)
![image](./screenshots/Screenshot_20240813_232847.png)
![image](./screenshots/Screenshot_20240813_232900.png)

## 其他

建議通過 ADB 進行安裝：

```shell
adb install my-tv-0.apk
```

## TODO

* 支持回看
* 淺色菜單

## 感謝

[live](https://github.com/fanmingming/live)
