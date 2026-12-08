# Kế hoạch: chuyển động Liquid Glass cho HealthOS

Trạng thái: xong nhưng còn việc mở. Phase 0 đến 5 đã xong phần code; phase 2 đến 5 đã kiểm tra trên Pixel 8 ngày 08/12/2026. Còn chờ đo thời lượng mở và đóng theo khung hình, quay thêm một số video, chạy TalkBack trên máy, và video trên máy cho cổ SDF giữa nút và bảng cùng shared bounds của thẻ nhịp tim (hai phần này chủ dự án quyết định làm ngày 08/12/2026, đã xong code và unit test; xem mục 8). Nhánh: `feat/liquid-glass-ui`, PR #2 (đang mở). Ngày lập: 25/11/2026.

## 1. Mục tiêu

Liquid Glass của Apple là chất liệu kính và chuyển động được thiết kế như một khối. Bản hiện tại của app mới có phần chất liệu: kính mờ, khúc xạ ở viền, viền sáng. Về chuyển động, app chỉ có ba thứ rời rạc: thấu kính kéo trên thanh tab, quầng sáng dưới ngón tay, và lò xo khi nhấn.

Mục tiêu của đợt này là cho các bề mặt kính xuất hiện, nhập vào nhau, tách ra và đổi hình theo đúng nhịp của iOS 26. Thông số được đo theo các dự án đã hiệu chỉnh với iOS thật, không tự đặt.

**Tiêu chí hoàn thành:**
- Mỗi tương tác ở mục 4 có video quay trên máy. Các video đã quay đều quay trên điện thoại thật, không phải máy ảo (đợt kiểm tra 08/12/2026 dùng Pixel 8); một số tương tác vẫn chưa có video (xem mục 8).
- Thời lượng mở và đóng nằm trong khoảng ±15 % so với bảng thông số ở mục 3. Chưa đạt: hiện mới có unit test giải tích cho phần lò xo và một lần đo bảng mở trên máy thật ở phase 1, chưa đo thời lượng mở và đóng của bảng, menu, hộp thoại và thanh tab theo khung hình.

## 2. Những gì Apple và cộng đồng đã làm (nguồn ở cuối)

1. **Chuyển động là một phần của chất liệu.** Apple nói phần hình và phần chuyển động của Liquid Glass được thiết kế cùng nhau. Kính xuất hiện hoặc biến mất bằng cách tăng dần hoặc giảm dần độ khúc xạ và hiệu ứng thấu kính, không phải bằng cách mờ dần độ trong suốt (WWDC25 session 219).
2. **Nhập và đổi hình.** Các phần tử kính đặt trong cùng một `GlassEffectContainer` sẽ nhập vào nhau khi đủ gần; ngưỡng do tham số `spacing` quyết định. Khi một phần tử hiện ra hoặc ẩn đi, nó đổi hình từ phần tử kia sang thông qua `glassEffectID` (WWDC25 session 323). Kính không lấy mẫu từ kính khác, nên các phần tử phải được gom nhóm.
3. **Tương tác.** Với `.interactive()`, kính phản ứng khi chạm: phồng lên, phát sáng ở điểm chạm và co giãn đàn hồi theo ngón tay. Chạm trực tiếp được nhấn mạnh hơn so với dùng trackpad (HIG Motion).
4. **Thích nghi.** Kính đổi giữa sáng và tối theo nội dung nằm phía sau. Khi người dùng bật "giảm chuyển động" hoặc "giảm trong suốt", hiệu ứng được thay bằng dạng đơn giản hơn.
5. **Dự án mở đã làm được.**
   - `liquid_glass_widgets` (Flutter) có "Liquid Morph Engine": hai khối kính nối với nhau bằng shader SDF metaball, thông số lò xo đo từ trace 60 fps của iOS thật.
   - `fluidkit` (React) có metaball và lò xo.
   - Catalog của Kyant (thư viện app đang dùng) có sẵn `SdfShader.kt` (hợp mượt hai hình), `DampedDragAnimation` và `InteractiveHighlight`. App mới dùng hai thứ sau, chưa dùng SDF.

## 3. Thông số chuyển động (nguồn: Liquid Morph Engine, hiệu chỉnh với iOS 27)

| Chuyển động | Lò xo | Kết quả mong đợi |
|---|---|---|
| Mở bảng nổi từ nút kích hoạt | ω₀ = 17 rad/s, ζ ≈ 0.76 | Bay theo đường cong chữ J, vọt quá khoảng 2.5 %, xong sau khoảng 420 ms |
| Đóng bảng về nút | ω₀ = 18 rad/s, ζ ≈ 0.86 | Thu về tâm nút (scale 1.0 → 0.20), biến mất sau khoảng 280 ms |
| Nút rộng co lại khi mở | ω₀ = 25 rad/s, ζ = 0.94 | Từ viên dài co về hình tròn tại chỗ |
| Nút rộng nở lại khi đóng | ω₀ = 13 rad/s, ζ = 0.795 | Đạt đủ rộng ở khoảng 320 ms, rộng thêm 1.6 % ở khoảng 400 ms rồi trở lại |
| Nút giật nhẹ khi đóng | S(17, 0.70) − S(18, 1.0) | Đỉnh ở khoảng 183 ms, lệch 5–16 px, nén 0.96; ổn định sau khoảng 540 ms |
| Bán kính nhập SDF | 0 → 28 dp | Tạo "cổ" giọt nước nối hai khối khi chúng tách hoặc nhập |

Ghi chú về bảng:
- Độ đặc của kính không được giảm bằng alpha. Nó giữ nguyên cho tới khi bảng còn khoảng 25 % hành trình, rồi mới tan dần trong khúc hợp SDF.
- Khi bật giảm chuyển động: lò xo nhảy thẳng tới đích, đổi hình được thay bằng mờ dần ngắn khoảng 150 ms, và tắt phần giật nhẹ.

## 4. Phạm vi

### Hiện có, giữ lại
Chất liệu kính ba lớp, thấu kính kéo trên thanh tab và bộ chọn, quầng sáng khi chạm, viền sáng theo cảm biến nghiêng, các thành phần kính, màu nhấn và kiểu nền.

### Còn thiếu, sẽ làm (theo thứ tự ưu tiên)

1. **Nền tảng chuyển động**, trong `core/designsystem/motion/`:
   - `LiquidSprings`: các token ở mục 3, viết dưới dạng ω₀/ζ chuyển sang stiffness và damping của Compose.
   - `GlassMorphController`: open/close, các phase, giật nhẹ, xử lý giảm chuyển động.
   - Modifier `glassMaterialize(progress)`: tăng hoặc giảm lens, blur và viền sáng thay cho alpha.
   - `SdfUnionShader`: port từ `SdfShader.kt` của Kyant để hai capsule kính nhập vào nhau. Từ Android 13 trở lên dùng shader; từ Android 12 trở xuống thay bằng giao hai hình bo tròn.
2. **Thanh tab thu gọn khi cuộn** (như iOS 26): cuộn xuống thì thanh co thành viên nhỏ chỉ còn icon tab đang chọn, cuộn lên hoặc chạm thì nở lại. Có nhập và tách SDF với nút nổi bên cạnh.
3. **Menu và bảng đổi hình từ nút**:
   - Viên SOS trên Home: nhấn giữ thì bảng xác nhận mọc ra từ chính viên đó.
   - Nút "+" của Bữa ăn và Thuốc mở menu kính.
   - `GlassDialog` mọc từ nút kích hoạt, không bật ra giữa màn hình.
4. **Nhóm nút trên thanh công cụ**: các nút kính đứng gần nhau được nhập thành một khối và tách ra khi một nút mở rộng, ví dụ nút làm mới quay rồi tách ra.
5. **Chuyển màn**: màn con mọc ra từ thẻ được chạm (shared bounds), nút quay lại hình tròn đổi hình từ chính thẻ đó.
6. **Kính tự đổi sáng hoặc tối theo nội dung phía sau thanh tab**: lấy mẫu độ sáng vài lần mỗi giây và đổi có hysteresis.

### Ngoài phạm vi đợt này
Tính năng mới, backend, widget. Các tính năng đó đã nằm sẵn trên nhánh và không đụng lại.

## 5. Các phase

| Phase | Nội dung | Thời gian ước tính | Nghiệm thu | Trạng thái |
|---|---|---|---|---|
| 0 | Sửa hai lỗi còn lại: viên SOS hiện "SOS SOS", biểu tượng thanh trạng thái không đổi màu theo theme tối của app. Commit và push để PR có bản mới nhất. | 20 phút | Ảnh chụp sáng và tối | Xong |
| 1 | Nền tảng chuyển động (mục 4.1), kèm unit test cho phần toán lò xo: thời gian ổn định và độ vọt quá khớp bảng ±15 %. | 3–4 giờ | Test qua; trang demo trong Thư viện giao diện | Xong |
| 2 | Thanh tab thu gọn và nhập SDF (mục 4.2). | 2–3 giờ | Video cuộn Home: thu gọn và nở lại | Xong (còn chờ đo thời lượng thu gọn và nở lại theo khung hình) |
| 3 | Menu, bảng và hộp thoại đổi hình từ nút (mục 4.3). | 3 giờ | Video mở và đóng; đo thời lượng theo khung hình | Xong (còn chờ video GlassDialog mọc từ nút, đo thời lượng theo khung hình, và video cổ SDF giữa nút và bảng) |
| 4 | Nhóm nút trên thanh công cụ và chuyển màn (mục 4.4 và 4.5). | 3 giờ | Video | Xong (còn chờ video nút làm mới quay rồi tách, đo thời lượng theo khung hình, và video shared bounds của thẻ nhịp tim trên Home) |
| 5 | Kính thích nghi (mục 4.6) và hoàn thiện giảm chuyển động / giảm trong suốt. | 2 giờ | Video nền sáng/tối; video bật giảm chuyển động | Xong (còn chờ video kính thanh tab đổi tone khi nội dung phía sau chuyển từ sáng sang tối, và video chế độ giảm trong suốt) |

Sau mỗi phase sẽ có:
- Quay màn hình trên máy bằng `adb screenrecord` (thực tế đã quay trên điện thoại thật, đợt 08/12/2026 dùng Pixel 8), cắt khung hình để đo thời lượng, và gửi video cho bạn.
- Commit riêng cho phase đó.
- Push lên PR #2. PR 1 đã được merge ngày 24/11/2026, trước khi đợt này bắt đầu.

Mỗi phase dừng lại chờ bạn xem video trước khi sang phase sau.

## 6. Rủi ro

- **Hiệu năng:** shader SDF và việc ghi layer có thể tụt khung hình trên máy yếu. Mỗi phase sẽ đo frame time bằng `dumpsys gfxinfo`. Nếu quá 16 ms thì hạ độ phân giải của layer hoặc tắt SDF trên máy đó.
- **Phiên bản Android:** Android 12 trở xuống không có RuntimeShader, nên phần đổi hình dùng phương án hình học đơn giản hơn.
- **Ngân sách thời gian:** chỉ làm đúng 6 mục ở phần 4. Mục nào không đạt sau một lần làm thì báo lại, không kéo dài phiên.

## Nguồn

- [WWDC25 session 323: Build a SwiftUI app with the new design](https://developer.apple.com/videos/play/wwdc2025/323/)
- [WWDC25 session 219: Meet Liquid Glass](https://developer.apple.com/videos/play/wwdc2025/219/)
- [HIG: Motion](https://developer.apple.com/design/human-interface-guidelines/motion.md)
- [HIG: Materials](https://developer.apple.com/design/human-interface-guidelines/materials.md)
- [Liquid Glass technology overview](https://developer.apple.com/documentation/technologyoverviews/liquid-glass.md)
- [liquid_glass_widgets: Liquid Morph Engine (Flutter)](https://github.com/sdegenaar/liquid_glass_widgets/blob/main/docs/LIQUID_MORPH_ENGINE.md)
- [fluidkit (React)](https://github.com/runvendo/fluidkit)
- [LiquidGlassReference (SwiftUI)](https://github.com/conorluddy/LiquidGlassReference)
- [Understanding GlassEffectContainer](https://dev.to/arshtechpro/understanding-glasseffectcontainer-in-ios-26-2n8p)
- Kyant AndroidLiquidGlass catalog utils: `SdfShader.kt`, `DampedDragAnimation.kt`, `InteractiveHighlight.kt`

## 7. Nhật ký thực hiện

### Phase 0 (xong, đã push)
- Viên SOS chỉ còn một nhãn. Biểu tượng thanh trạng thái đổi theo theme của app.
- Ba lỗi chỉ lộ ra trên Galaxy S21 (cỡ chữ 1,3 lần) đã được sửa:
  - Chữ mặc định màu đen trên nền tối.
  - Đơn vị số liệu bị ngắt giữa từ.
  - Nhãn tab và lời chào bị cắt.

### Phase 1 (xong, đã push)
- Có 20 unit test. Số đo theo phép tính giải tích khớp bảng ở mục 3, sai lệch trong khoảng ±15 %.
- Video trên máy thật: bảng mở bay theo đường cong chữ J, đạt 98 % kích thước sau khoảng 308 ms.

### Phase 1.5: hiệu năng (phát sinh khi đo trên máy thật)
Đo bằng `dumpsys gfxinfo framestats` trên Galaxy S21, màn hình 120 Hz.

| Tình huống | Trước | Sau |
|---|---|---|
| Home đứng yên | 50–60 khung/giây vẽ lại liên tục, 34 ms mỗi khung | 0 khung |
| Cuộn Home, trung vị | 47 ms (đỉnh 191 ms khi thẻ còn bo góc dạng Path) | 28–40 ms |
| Cuộn Home, toàn nền đặc (mức sàn) | | 18,8 ms |
| Cuộn màn Tôi, trung vị | 141 ms (khi thẻ còn bo góc dạng Path) | 25 ms |

Các thay đổi đã làm:
- Quả cầu VitalOrb chỉ thở 2 nhịp khi xuất hiện hoặc khi đổi nhóm điểm.
- Thẻ nội dung dùng chất liệu thường: không lấy mẫu backdrop, bo góc rrect tăng tốc phần cứng.

Việc còn mở, sẽ làm trước phase 2:
- Khi đổi hình, app chỉ đạt khoảng 24 khung/giây (41,7 ms mỗi khung).
- Toàn bộ màn hình bị ghi vào layer ở mọi khung để thanh tab lấy mẫu, kể cả ở chế độ nền đặc.
- Mục tiêu: trung vị dưới 12 ms khi cuộn, và từ 60 khung/giây trở lên khi đổi hình.

### Gói hiệu năng (xong)
Đo trên Galaxy S21 (Android 15, cỡ chữ 1,3 lần). Cột "bây giờ" là bản benchmark có R8, baseline profile và biên dịch speed-profile, tương đương bản cài từ Google Play.

| Chỉ số | Bản debug ban đầu | Bây giờ |
|---|---|---|
| Mở app lạnh | 1.050 ms | 169–192 ms |
| Chuyển tab, khung giật nhất (p99) | 150–600 ms | 29–125 ms |
| Cuộn Home, trung vị | 47 ms | 12,8 ms (9 % số khung quá 16 ms) |
| Cuộn màn Tôi, trung vị | 22–25 ms | 12,2 ms |
| Home đứng yên | 50–60 khung/giây | 0 khung |

Nguyên nhân và cách sửa:
- **Bản debug:** Compose chạy kèm các kiểm tra debug và mã không được tối ưu. Đã bật R8, sinh baseline profile trên chính máy này, và thêm build type `benchmark` để đo.
- **Kính lấy mẫu backdrop thừa:**
  - Viên chọn và hàng icon ẩn của thanh tab giờ chỉ lấy mẫu khi đang nhấn.
  - Hiệu ứng mép cuộn dùng gradient thay cho blur trực tiếp.
  - Kính chỉ nằm trên nền tĩnh và thẻ nội dung không còn lấy mẫu trực tiếp.
- **Chuyển tab:** NavHost trước đây dùng fade mặc định 700 ms. Giờ là crossfade 150 ms, và các tab hiện dữ liệu đã lưu ngay (snapshot_cache trong Room, dữ liệu được coi là mới trong 60 giây).
- **R8:** đã thêm keep rule cho constructor của ActionCallback của widget, vì R8 xóa chúng làm nút widget crash. Kho token mã hóa vẫn giữ phiên sau 4 lần đóng hẳn app.

### Phase 2: thanh tab thu gọn và nhập SDF (xong, còn việc mở)
- Tín hiệu cuộn dùng chung nằm ở `core/designsystem/motion/CollapsingChrome.kt`. AppNavHost gắn một `nestedScroll` quanh toàn bộ màn hình, nên không màn tab nào phải tự theo dõi hướng cuộn.
- Có hysteresis: cuộn xuống 48 dp thì thu gọn, cuộn lên 32 dp thì nở lại, đổi hướng thì đếm lại từ đầu. Thanh tự nở lại khi màn hình kéo chạm đỉnh, khi đổi tab, khi quay về từ màn con, hoặc khi chạm vào viên thu gọn.
- `navigation/BottomBar.kt` có ba dạng: thanh đầy đủ (giữ nguyên như cũ), dạng đang đổi hình, và viên kính 72 dp ở mép đầu chỉ còn icon tab đang chọn. Viên này có nhãn TalkBack và vùng chạm lớn hơn 48 dp.
- Khi đổi hình, thân thanh và "giọt" mang tab đang chọn được vẽ chung bằng `GlassMorphPair`, chạy trên hai lò xo khác nhau:
  - Thu gọn: WideTriggerCollapse cho thân thanh, OpenPlatter cho giọt.
  - Nở lại: WideTriggerSplash cho thân thanh, ClosePlatter cho giọt.
  - Nhờ lệch nhịp, giọt tách khỏi thân thanh qua cổ SDF rồi nhập lại. Từ Android 12 trở xuống dùng phương án hình học sẵn có.
  - Bán kính nhập bằng 0 khi đứng yên và đạt tối đa 28 dp ở giữa hành trình.
- Hiệu năng: chỉ đổi dạng mới recompose, giá trị animation chỉ đọc trong draw và layer. Khi đứng yên không có khung vẽ thêm. Dạng đang đổi hình chỉ lấy mẫu backdrop trong lúc lò xo chạy. Layout của thanh không đổi kích thước nên khoảng chừa dưới màn hình giữ nguyên.
- Khi bật giảm chuyển động, thanh nhảy thẳng giữa hai dạng.
- Đã kiểm tra: `assembleDebug`, `testDebugUnitTest` (thêm 14 test trong `CollapsingChromeTest`) và `lintDebug` đều BUILD SUCCESSFUL.
- Video cuộn Home và số đo `dumpsys gfxinfo` khi cuộn đã có trong mục kiểm tra trên Pixel 8 bên dưới.
- Còn chờ: đo thời lượng thu gọn và nở lại theo khung hình để so với bảng ở mục 3.

### Phase 3: menu, bảng và hộp thoại mọc ra từ nút (xong, còn việc mở)
- Phần dùng chung nằm ở `core/designsystem/motion/OriginMorph.kt`:
  - `GlassMorphAnchor` ghi nhớ vị trí nút kích hoạt. Vị trí chỉ được tính khi bắt đầu đổi hình, nên nút nằm trong nội dung cuộn không tốn gì khi cuộn.
  - Các hàm hình học: dịch theo đường cong chữ J, tỉ lệ bảng (dùng chung với `GlassMorphController`), độ hiện của chữ, và chỗ đặt menu cạnh nút. Menu mở xuống dưới nếu đủ chỗ, không thì mở lên trên, và luôn nằm trong màn hình.
- `core/designsystem/component/GlassMorphPopover.kt` là bảng kính nhỏ mọc từ nút, chạy bằng `GlassMorphController`:
  - Kính hiện ra bằng `glassMaterialize`, không mờ dần bằng alpha. Khi đóng, bảng thu về nút và nút giật nhẹ.
  - Bảng được vẽ như overlay của GlassRoot, nên vẫn nằm dưới và bị ẩn sau khóa ứng dụng như GlassDialog.
  - Hành vi như hộp thoại: nút back, chạm ra ngoài hoặc thao tác dismiss của TalkBack đều đóng bảng. Có pane title, nội dung phía sau bị ẩn khỏi TalkBack, và bảng không nhận chạm khi đang đóng.
  - Cùng file có thêm `GlassMenuItem` (cao tối thiểu 48 dp, chữ xuống dòng khi cỡ chữ lớn) và `GlassToolbarMenuItem`.
- Viên SOS trên Home: nhấn giữ thì bảng xác nhận mọc ra từ chính viên, làm tối nền, rồi chọn "Hủy" hoặc "Gửi SOS".
  - "Gửi SOS" vẫn mở `SosCountdownActivity` như trước, nên vẫn còn đếm ngược 5 giây để hủy.
  - Nhãn TalkBack của thao tác nhấn giữ đổi thành "mở xác nhận gửi SOS".
- Nút "+" trên thanh công cụ của Bữa ăn và Thuốc mở menu kính:
  - Bữa ăn trước đây không có "+" trên thanh công cụ, nên đã thêm một nút. Menu có "Chụp món ăn" và "Nhập thủ công"; hai nút lớn trong trang vẫn giữ nguyên.
  - Menu của Thuốc có "Thêm lịch thuốc". Khi thông báo đang tắt thì có thêm "Bật thông báo nhắc thuốc", cũng là thao tác đã có sẵn trong thẻ cảnh báo.
- `GlassDialog` có thêm tham số `origin`:
  - Khi có `origin`, hộp thoại bay theo đường chữ J từ nút, kính hiện bằng `glassMaterialize`, màn tối nền theo kính, và khi đóng thì thu về nút.
  - Khi không có `origin`, hộp thoại giữ nguyên cách hiện cũ.
  - Đã truyền `origin` ở các chỗ có nút rõ ràng: nút Đăng xuất (Tôi), nút Bổ sung thuốc (chi tiết thuốc), dòng Thêm widget (Cài đặt), và hai nút trong Thư viện giao diện.
- Giảm chuyển động: bảng nằm yên tại chỗ và kính hiện dần trong 150 ms, giống cách `GlassMorphController` đang làm. Nút không giật.
- Hiệu năng: giá trị animation chỉ được đọc trong layer và draw, và chỉ đổi trạng thái mở hoặc đóng mới recompose. Kính lấy mẫu nền chỉ khi bảng đang hiện. Màn hình đứng yên không có khung vẽ thêm.
- Từ Android 12 trở xuống, `glassMaterialize` dùng đường dự phòng sẵn có.
- Cổ SDF nối giữa nút và bảng (thêm ngày 08/12/2026): nút nằm trong màn hình còn bảng nằm trong overlay, nên `GlassMorphPopover` vẽ cổ ngay trong overlay bằng `sdfMorphNeck`, lấy vị trí nút trong cửa sổ và khung bảng đang bay (`morphPlatterRect`). Khi bật giảm chuyển động thì không vẽ cổ. Test: `OriginMorphTest`, `LiveUnionShapeTest`, `GlassMorphControllerTest`. Còn chờ video trên máy.
- Đã kiểm tra: `assembleDebug`, `testDebugUnitTest` (thêm 11 test trong `OriginMorphTest`) và `lintDebug` đều BUILD SUCCESSFUL.
- Video menu "+" và bảng SOS cùng số đo `dumpsys gfxinfo` khi mở và đóng menu "+" đã có trong mục kiểm tra trên Pixel 8 bên dưới.
- Còn chờ: video `GlassDialog` mọc từ nút và thu về nút, và đo thời lượng mở và đóng của bảng, menu và hộp thoại theo khung hình để so với ngưỡng ±15 %.

### Phase 4: nhóm nút trên thanh công cụ và chuyển màn (xong, còn việc mở)
- Nhóm nút trên thanh công cụ (`core/designsystem/component/GlassToolbar.kt`, hình học ở `core/designsystem/motion/ToolbarSplit.kt`):
  - Khi đứng yên, cả nhóm vẫn là một viên kính, lấy mẫu backdrop một lần như trước.
  - Nút ở đầu hoặc cuối nhóm tách ra thành viên tròn riêng khi đang bận (nút làm mới quay trong lúc tải lại) hoặc khi menu của nó đang mở. Trong lúc tách, nhóm và nút được vẽ chung bằng `GlassMorphPair`: nút trượt ra ngoài 10 dp qua cổ SDF, xong việc thì nhập lại. Bán kính nhập bằng 0 khi đứng yên và tối đa 28 dp ở giữa hành trình.
  - Tách dùng lò xo OpenPlatter, nhập lại dùng ClosePlatter. Mỗi lúc chỉ một nút được tách; nhóm chỉ có một nút (màn Tôi) thì nút chỉ quay, không tách.
  - Đã gắn vào nút làm mới của Bữa ăn, Thuốc và Tôi (`busy = state.refreshing`) và nút "+" có menu (`GlassToolbarMenuItem`). Nút đang bận có trạng thái TalkBack "Đang làm mới".
- Chuyển màn bằng shared bounds (`core/designsystem/motion/SharedBounds.kt`, `navigation/SharedBoundsNavigation.kt`):
  - NavHost nằm trong `SharedTransitionLayout`. Thẻ dùng `SharedBoundsSource`, còn `DetailScaffold` tự gắn shared bounds cho gốc màn con và cho nút quay lại.
  - Màn con mọc ra từ thẻ được chạm, khi quay lại thì thu về thẻ đó. Nút quay lại hình tròn cũng đổi hình từ chính thẻ. Lò xo: mở dùng OpenPlatter, thu về dùng ClosePlatter.
  - Đã gắn: Home (thẻ bước chân sang Bảng xếp hạng) và Tôi (các dòng Bạn bè, Bảng xếp hạng, An toàn, Đo nhịp tim, Cài đặt).
  - Khóa có kèm route của màn gốc, nên khi crossfade giữa hai tab, thẻ của hai tab không đổi hình sang nhau. Đổi tab vẫn là crossfade 150 ms; riêng các màn mọc từ thẻ dùng crossfade 420 ms.
  - Thẻ nhịp tim trên Home (thêm ngày 08/12/2026): màn đo nhịp tim mọc ra từ thẻ nhờ khóa riêng `SharedScreens.PPG_HEART_RATE_TILE`. Nút "Đo nhịp tim" ở hàng thao tác nhanh mở cùng màn đó nhưng không mang khóa (`PpgRoute(source = null)`), nên chỉ crossfade, không mọc nhầm từ thẻ. Test: `SharedBoundsOriginTest`. Còn chờ video trên máy.
- Giảm chuyển động: nút không quay, tách và nhập nhảy thẳng, màn con chỉ crossfade như cũ.
- Hiệu năng: giá trị animation chỉ đọc trong layer và draw, chỉ đổi giữa dạng gộp và dạng tách mới recompose. Khi đứng yên không có khung vẽ thêm. Shared bounds chỉ vẽ trong overlay trong lúc chuyển màn. `SharedTransitionLayout` bật lookahead cho cây màn hình, nên cần đo lại khi cuộn và chuyển tab trên máy.
- Từ Android 12 trở xuống, `GlassMorphPair` dùng đường hình học sẵn có.
- Đã kiểm tra: `assembleDebug`, `testDebugUnitTest` (thêm 7 test trong `ToolbarSplitTest` và 1 test trong `SharedBoundsTest`) và `lintDebug` đều BUILD SUCCESSFUL.
- Video mở màn An toàn từ màn Tôi, video nút "+" tách khỏi nhóm khi menu mở, và số đo `dumpsys gfxinfo` khi cuộn, đổi tab và chuyển màn đã có trong mục kiểm tra trên Pixel 8 bên dưới.
- Còn chờ: video nút làm mới quay rồi tách khỏi nhóm trong lúc tải lại, và đo thời lượng tách nút và chuyển màn theo khung hình.

### Phase 5: kính thích nghi và hoàn thiện giảm chuyển động / giảm trong suốt (xong, còn việc mở)
- Kính thanh tab tự đổi sáng hoặc tối theo nội dung phía sau (`core/designsystem/motion/AdaptiveGlassTone.kt`, gắn ở `navigation/BottomBar.kt` và `navigation/AppNavHost.kt`):
  - Chỉ lấy mẫu khi có yêu cầu: mỗi bước cuộn làm nội dung dưới thanh di chuyển (một `nestedScroll` quan sát quanh khối màn hình, không tiêu thụ cuộn), khi thanh đổi dạng, khi thanh hiện lại, và một lần sau khi chuyển màn 750 ms. Nhiều nhất 4 lần mỗi giây, cộng một lần cuối khi nội dung dừng. Màn hình đứng yên không lấy mẫu và không có khung vẽ thêm.
  - Mỗi lần lấy mẫu chỉ vẽ vùng backdrop nằm ngay sau thanh (cả thanh, hoặc riêng viên thu gọn) vào một bitmap phần cứng 16×4 rồi đọc lại. Không invalidate gì trên màn hình.
  - Độ sáng tính theo L* trung bình trong không gian tuyến tính. Có hysteresis: dưới 40 thì chuyển sang kính tối, trên 60 thì sang kính sáng, ở giữa thì giữ nguyên, nên nội dung xám trung tính không làm thanh nhấp nháy.
  - Khi đổi tone, kính, icon và màu nhấn của thanh chuyển dần sang bộ màu của giao diện ngược lại trong 250 ms (150 ms khi bật giảm chuyển động). Chỉ lúc đổi tone mới recompose.
  - Kính đục (giảm trong suốt, Android 10 và 11) giữ màu theo theme và không lấy mẫu.
- Giảm chuyển động cho các phần đã thêm ở phase 2 đến 4 (`core/designsystem/motion/ReducedMotionFade.kt`):
  - Thanh tab thu gọn và nở lại: nhảy thẳng sang dạng mới rồi hiện dần trong 150 ms, thay cho đổi hình.
  - Nhóm nút trên thanh công cụ: tách và nhập nhảy thẳng, phần kính hiện dần trong 150 ms, icon giữ nguyên.
  - Màn con mọc từ thẻ: crossfade 150 ms thay cho 420 ms.
  - Menu, bảng và hộp thoại vẫn dùng đường giảm chuyển động sẵn có của `GlassMorphController` (đứng yên, kính hiện dần 150 ms, nút không giật).
- Giảm trong suốt: đã rà lại, mọi bề mặt mới của phase 2 đến 4 đều đi qua `glassRendering`, nên tự dùng chất liệu đục.
- Đã kiểm tra: `assembleDebug`, `testDebugUnitTest` (thêm 14 test trong `AdaptiveGlassToneTest`: hysteresis, tính L*, giãn cách lấy mẫu, không lấy mẫu khi không có yêu cầu) và `lintDebug` đều BUILD SUCCESSFUL.
- Video giao diện sáng, video bật giảm chuyển động và số đo `dumpsys gfxinfo` khi cuộn Home có lấy mẫu tone kính đã có trong mục kiểm tra trên Pixel 8 bên dưới.
- Còn chờ: video kính thanh tab đổi tone khi nội dung phía sau chuyển từ sáng sang tối, và video chế độ giảm trong suốt.

### Kiểm tra trên Pixel 8 (08/12/2026)
Đo bằng `dumpsys gfxinfo` trên Pixel 8 (Android 17, màn hình 120 Hz), bản benchmark có R8 và baseline profile, dữ liệu từ backend chạy trên máy dev.

| Tình huống | Trung vị | Khung giật nhất (p99) | Tỉ lệ khung giật |
|---|---|---|---|
| Cuộn Home 10 lần (có thanh tab thu gọn và lấy mẫu tone kính) | 8 ms | 32 ms | 1,76 % |
| Home đứng yên 6 giây | 0 khung | | |
| Đổi tab 10 lần | 8 ms | 34 ms | 1,85 % |
| Menu "+" của Bữa ăn mở và đóng 2 lần, nút làm mới | 10 ms | 31 ms | 1,00 % |
| Mở màn An toàn từ màn Tôi (shared bounds), lần đầu sau khi mở app | 12–16 ms | 48–150 ms | 17–30 % |
| Mở màn An toàn, các lần sau | 11–12 ms | 40 ms | 3–4 % |
| Mở màn An toàn lần đầu, sau khi sửa lớp mờ chéo (5 lần đo) | 9–10 ms | 46–57 ms | 2,6–4 % |
| Cuộn Home ở giao diện sáng | 11 ms | 25 ms | 0,59 % |

- Mục tiêu "trung vị dưới 12 ms khi cuộn" đã đạt. Màn hình đứng yên không vẽ khung nào.
- Đã thấy chạy đúng trên máy: thanh tab thu gọn thành viên 72 dp khi cuộn xuống và nở lại khi cuộn lên; menu "+" mọc từ nút và nút "+" tách khỏi nhóm khi menu mở; bảng xác nhận SOS mọc từ viên SOS và làm tối nền; màn An toàn mọc từ dòng trong màn Tôi.
- Lần mở đầu tiên của màn An toàn sau khi khởi động lạnh vẫn giật. Hành trình sinh profile (`baselineprofile/.../HealthOsJourney.kt`) giờ mở thêm màn An toàn (chỉ xem, không bấm gì) và profile đã được sinh lại trên Pixel 8: profile mới có 45 rule cho `SafetyScreen`, và các màn Home, Tôi, Bữa ăn, Thuốc, thanh tab đều có nhiều rule hơn trước. Dù vậy, đo lại hai lần khởi động lạnh vẫn thấy 17–26 % khung giật, p99 65–73 ms. Thiếu profile không phải nguyên nhân chính.
- Trace Perfetto (08/12/2026) cho thấy luồng chính không phải nguyên nhân: RenderThread mất 15–20 ms mỗi khung trong khoảng 300 ms màn hình mọc ra. Hiệu ứng mờ chéo mặc định của `sharedBounds` áp alpha ở đúng kích thước khung đang lớn dần, nên mỗi khung GPU phải cấp phát lại hai ảnh offscreen mới (thẻ và màn hình). Nút Back mọc ra từ thẻ cũng có bốn lớp kính (blur, lens, viền, bóng) đổi kích thước theo từng khung. Lần mở sau đỡ hơn vì bộ đệm của GPU đã có sẵn các kích thước này.
- Cách sửa: `motion/SharedBounds.kt` tắt fade của `sharedBounds` và đặt `animateEnterExit()` sau nó, để lớp mờ chéo giữ một kích thước trong suốt hiệu ứng; vùng cắt khi bay dùng góc bo thường thay cho squircle (`fastOutlineShape`). `DetailScaffold` vẽ nút Back bằng vật liệu phẳng trong lúc nó đang mọc ra (`sharedBackButtonMorphing()`), rồi trả lại kính đầy đủ khi hiệu ứng dừng. Kết quả lần mở đầu: giật từ khoảng 14,5 % (đo lại trước khi sửa) xuống 2,6–4 %. Khung chậm còn lại là lần dựng đầu tiên trên luồng chính (khoảng 40 ms), p99 vì thế vẫn 46–57 ms. Video kiểm tra cho thấy hiệu ứng mở và đóng vẫn giữ dáng cũ.
- Giao diện sáng: kính thanh tab và viên thu gọn chuyển sang tone sáng theo nội dung phía sau.
- Giảm chuyển động (đặt tạm `animator_duration_scale` bằng 0 rồi trả lại): menu "+" nằm đúng chỗ 100 ms sau khi bấm, không bay ra; thanh tab chuyển thẳng sang viên thu gọn.
- Video đã quay (không đưa vào repo): thanh tab thu gọn, menu "+", bảng SOS, mở màn An toàn, giao diện sáng, giảm chuyển động.

## 8. Việc còn mở (cập nhật 08/12/2026)

Cần làm trên Pixel 8:
- Đo thời lượng mở và đóng theo khung hình (quay bằng `adb screenrecord` rồi đếm khung) cho bảng, menu, hộp thoại và thanh tab, so với ngưỡng ±15 % ở mục 3. Hiện mới có unit test giải tích cho phần lò xo và một lần đo bảng mở trên máy thật ở phase 1.
- Quay thêm các video còn thiếu: `GlassDialog` mọc từ nút, nút làm mới quay rồi tách khỏi nhóm, kính thanh tab đổi tone khi nội dung phía sau chuyển từ sáng sang tối, và chế độ giảm trong suốt.
- Bật TalkBack chạy thử trên máy. Các nhãn TalkBack nêu ở phase 2 đến 4 mới chỉ được rà trong code.
- Quay video cổ SDF giữa nút và bảng hoặc menu (bảng SOS, menu "+"), và màn đo nhịp tim mọc ra từ thẻ nhịp tim trên Home.

Hai quyết định trước đây còn mở đã chốt ngày 08/12/2026: chủ dự án chọn làm cả cổ SDF giữa nút và bảng lẫn shared bounds cho thẻ nhịp tim. Cả hai đã xong code và unit test (xem phase 3 và phase 4 ở trên); chỉ còn video trên máy.
