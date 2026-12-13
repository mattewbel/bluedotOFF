package app.bluedotoff

import android.content.Context

/** Short answers at the top of Help, for the way the person connects (owner + GPT 2026-10-28): what they
 *  understood during setup is easy to forget days later. Same facts as the longer Help topics below them. */
object UsageGuide {
    fun caption(pcOnly:Boolean,shizuku:Boolean=false)=if(shizuku)"Shizuku로 시작해서 쓰는 경우의 안내예요." else if(pcOnly)"PC로 시작해서 쓰는 경우의 안내예요." else "Wi-Fi로 연결해서 쓰는 경우의 안내예요."
    fun items(pcOnly:Boolean,shizuku:Boolean=false)=everydayItems(pcOnly,shizuku)+
        if(pcOnly&&!shizuku)emptyList() else listOf("감시가 갑자기 멈추면 어떻게 하나요?" to
            if(shizuku)"Shizuku 방식에서는 USB 디버깅이나 무선 디버깅 중 하나와 백그라운드 감시를 켜 둬야 해요. 둘 다 꺼지면 감시가 멈춰요. 감시 도우미가 종료되면 Shizuku와 디버깅 조건이 갖춰졌을 때 앱을 열지 않아도 다시 시작을 시도해요. 반복 시작은 한 시간에 최대 3회로 제한해요. 조건이 돌아오지 않으면 다른 연결 방식으로 자동 전환하지 않아요."
            else "USB 디버깅과 백그라운드 감시를 켜 둔 상태에서 감시 도우미가 종료되면, 자동 관리가 켜져 있고 Wi-Fi에 연결된 경우 앱을 열지 않아도 다시 시작을 시도해요. 반복 시작은 한 시간에 최대 3회로 제한해요. 복구가 늦거나 멈춘 알림이 남으면 bluedotOFF를 열어 확인해 주세요.")
    private fun everydayItems(pcOnly:Boolean,shizuku:Boolean)=if(shizuku)listOf(
        "평소에는 어떻게 쓰나요?" to "새로 숨길 앱은 홈의 ‘앱 추가’로 넣어요. Shizuku로 시작한 백그라운드 감시가 켜져 있는 동안 숨김이 풀린 앱을 감지하는 대로 다시 숨겨요. 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두세요. 둘 다 끄면 감시가 멈추며 다른 연결 방식으로 자동 전환하지 않아요.",
        "재부팅하면 무엇을 해야 하나요?" to "‘앱을 열 때 자동 재적용’이 켜져 있고 Shizuku와 USB 디버깅 또는 무선 디버깅 중 하나가 켜져 있으면 감시를 다시 시작하고 풀린 숨김도 다시 적용해요. Shizuku가 저절로 켜지지 않으면 Shizuku를 켠 뒤 bluedotOFF를 열어주세요. 조건이 없으면 다른 연결 방식으로 자동 전환하지 않아요.",
        "은행 앱이 안 열리면 어떻게 하나요?" to "USB 디버깅이나 무선 디버깅, 개발자 옵션이 켜져 있으면 일부 은행·결제 앱이 열리지 않을 수 있어요. Shizuku 감시를 멈추려면 USB 디버깅과 무선 디버깅을 모두 끄세요. 다시 쓸 때는 개발자 옵션에서 둘 중 하나를 켜고 Shizuku를 시작한 뒤 bluedotOFF를 열어주세요.")
    else listOf(
        "평소에는 어떻게 쓰나요?" to if(pcOnly)"새로 숨길 앱은 홈의 ‘앱 추가’로 넣어요. PC로 시작한 백그라운드 감시가 켜져 있는 동안 숨김이 풀린 앱을 감지하는 대로 다시 숨겨요."
            else "새로 숨길 앱은 홈의 ‘앱 추가’로 넣어요. 백그라운드 감시를 켜 두면 숨김이 풀린 앱을 감지하는 대로 다시 숨기고, 꺼져 있으면 홈의 ‘다시 적용할 앱’ 줄에서 다시 숨길 수 있어요.",
        "재부팅하면 무엇을 해야 하나요?" to if(pcOnly)"휴대폰을 재시작하거나 bluedotOFF를 업데이트하면 감시가 멈춰요. PC에 연결해 시작 명령을 다시 실행해 주세요."
            else "백그라운드 감시, 자동 관리, ‘앱을 열 때 자동 재적용’이 모두 켜져 있으면 Wi-Fi에 연결될 때 감시를 다시 켜고 풀린 숨김도 다시 적용해요. 그렇지 않으면 Wi-Fi에 연결된 상태에서 bluedotOFF를 열어주세요.",
        "은행 앱이 안 열리면 어떻게 하나요?" to if(pcOnly)"USB 디버깅이나 개발자 옵션이 켜져 있으면 일부 은행·결제 앱이 열리지 않을 수 있어요. 잠시 USB 디버깅을 끄고, 그래도 안 되면 개발자 옵션을 꺼주세요. 다시 쓸 때는 개발자 옵션과 USB 디버깅을 켠 뒤 PC에서 시작 명령을 다시 실행해 주세요."
            else "USB 디버깅이나 개발자 옵션이 켜져 있으면 일부 은행·결제 앱이 열리지 않을 수 있어요. 잠시 USB 디버깅을 끄고, 그래도 안 되면 개발자 옵션을 꺼주세요. 다시 쓸 때는 개발자 옵션을 켠 뒤 Wi-Fi에서 bluedotOFF를 열어주세요. 백그라운드 감시를 쓰려면 USB 디버깅도 켜주세요.")
    /** Plain text for the share sheet, e.g. to send it to oneself. */
    fun text(c:Context,pcOnly:Boolean,shizuku:Boolean=false)=(listOf("bluedotOFF · "+UiText.text(c,caption(pcOnly,shizuku)))+items(pcOnly,shizuku).map{(q,a)->UiText.text(c,q)+"\n"+UiText.text(c,a)}).joinToString("\n\n")
}
