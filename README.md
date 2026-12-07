# 우리집 · sHome 연결 테스트

직방 sHome 계정으로 로그인해서 조명·난방이 조회되고 제어되는지 확인하는 웹앱입니다. Home Assistant 없이 사용합니다.

직방 sHome에 직접 연결하는 [안드로이드 앱 구현 계획](PLAN.md)과 추가 기능 후보를 확인할 수 있습니다.

## 실행

Python 3.11 이상에서 이 폴더를 열고 실행합니다.

```sh
python -m pip install -r requirements.txt
python -m uvicorn app:app --host 127.0.0.1 --port 3000
```

실행한 컴퓨터에서 브라우저로 http://127.0.0.1:3000 을 엽니다. 기존 sHome 계정은 앱의 로그인 폼에 입력합니다. 로그인 요청 후 서버는 비밀번호를 보관하지 않습니다. 토큰은 서버 메모리에만 보관하며 연결 해제, 30분 동안 미사용 또는 서버 재시작 시 해당 세션이 끝납니다.

## 확인할 동작

1. 로그인한 뒤 조명과 난방이 실제 집의 목록과 일치하는지 확인합니다.
2. 조명 하나를 켜거나 끕니다. 화면의 반영 메시지와 실제 조명 상태를 확인합니다.
3. 난방 하나의 전원과 희망 온도를 변경합니다. 월패드에서 반영을 확인한 뒤 이전 설정으로 돌려놓습니다.

로그인 후 기기가 없거나 일부 조회가 실패하면 화면의 세대 유형과 상태 메시지를 확인합니다. MHPS와 레거시 방식 모두 조회를 시도하며, 레거시에서는 sHome 서버가 지원 대상 조명 및 난방 모델을 노출해야 합니다. 구형 난방의 현재 온도는 월패드 구성에 따라 정확하지 않을 수 있습니다. 이 앱은 명령을 보낸 후 두 차례 상태를 읽으며, 확인되지 않은 명령을 자동으로 다시 보내지는 않습니다.

## 출처

- MHPS 요청 형식 및 기기 매핑의 출처는 MIT 라이선스의 [ripe-avocado/shome_ha](https://github.com/ripe-avocado/shome_ha)입니다. [업스트림 라이선스](UPSTREAM-LICENSE)
- 레거시 기기 모델과 요청 형식은 [LuterGS/shome_ha_integration](https://github.com/LuterGS/shome_ha_integration)을 참고했습니다.
- 거실 사진 출처. [Unsplash](https://images.unsplash.com/photo-1600210492486-724fe5c67fb0)
