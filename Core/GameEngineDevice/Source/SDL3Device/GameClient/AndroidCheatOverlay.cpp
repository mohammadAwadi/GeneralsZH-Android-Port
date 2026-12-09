/*
**      Command & Conquer Generals Zero Hour(tm)
**      Copyright 2025 Electronic Arts Inc.
**
**      This program is free software: you can redistribute it and/or modify
**      it under the terms of the GNU General Public License as published by
**      the Free Software Foundation, either version 3 of the License, or
**      (at your option) any later version.
*/

#include "SDL3Device/GameClient/AndroidCheatOverlay.h"

#if defined(__ANDROID__)

#include <SDL3/SDL_system.h>
#include <jni.h>

#if defined(_ALLOW_DEBUG_CHEATS_IN_RELEASE)

#include "Common/MessageStream.h"
#include "GameLogic/GameLogic.h"
#if defined(RTS_ZEROHOUR)
#include "Common/Player.h"
#include "Common/PlayerList.h"
#include "GameClient/Drawable.h"
#include "GameClient/InGameUI.h"
#include "GameLogic/GXSinglePlayerCheat.h"
#include "GameLogic/Object.h"
#endif

#include <mutex>
#include <deque>
#include <vector>
#include <cstdio>

namespace
{
        std::mutex s_commandMutex;
        std::deque<int> s_pendingCommands;

        bool s_visibilityKnown = false;
        bool s_lastVisible = false;

        bool callActivity(const char* name, const char* signature, const jvalue* args)
        {
                JNIEnv* jni = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
                jobject activity = static_cast<jobject>(SDL_GetAndroidActivity());

                if (jni == nullptr || activity == nullptr)
                        return false;

                jclass activityClass = jni->GetObjectClass(activity);
                jmethodID method = jni->GetMethodID(activityClass, name, signature);
                bool called = false;

                if (method != nullptr)
                {
                        jni->CallVoidMethodA(activity, method, args);
                        called = true;
                }

                if (jni->ExceptionCheck())
                {
                        jni->ExceptionClear();
                        called = false;
                }

                jni->DeleteLocalRef(activityClass);
                jni->DeleteLocalRef(activity);
                return called;
        }

        void updateVisibility()
        {
                // Keep the overlay available in Shell and non-multiplayer modes.
                // Multiplayer commands remain blocked independently in executeCommand().
                const bool visible = TheGameLogic == nullptr ||
                        !TheGameLogic->isInMultiplayerGame();

                if (s_visibilityKnown && visible == s_lastVisible)
                        return;

                jvalue args[1];
                args[0].z = visible ? JNI_TRUE : JNI_FALSE;

                if (callActivity("setCheatOverlayVisible", "(Z)V", args))
                {
                        s_visibilityKnown = true;
                        s_lastVisible = visible;
                }
        }
#if defined(RTS_ZEROHOUR)
        // GeneralsX @feature Android port 09/12/2026 Commands 10 and 11 go through the logic-side
        // cheat message (GXSinglePlayerCheat.h), so a replay repeats them: instant build for every
        // side, and switching the owner of the selected unit between enemy and ally.
        void showMessage(const WideChar *text)
        {
                if (TheInGameUI != nullptr)
                        TheInGameUI->messageNoFormat(UnicodeString(text));
        }

        // Command numbers the Java overlay sends (CheatOverlayView): 0-9 the classic cheats, 10
        // instant build for everyone, PLAYERS_REQUEST for the diplomacy matrix, and
        // DIPLOMACY_BASE + (a * MAX_PLAYER_COUNT + b) * 2 + (ally ? 1 : 0) to set sides a and b.
        const int INSTANT_BUILD_ALL_COMMAND = 10;
        const int PLAYERS_REQUEST = 100;
        const int LAST_MAN_STANDING_OFF = 101;
        const int LAST_MAN_STANDING_ON = 102;
        const int DIPLOMACY_BASE = 200;
        const int DIPLOMACY_END = DIPLOMACY_BASE + MAX_PLAYER_COUNT * MAX_PLAYER_COUNT * 2;

        void sendInstantBuildAll()
        {
                if (!GXSinglePlayerCheat::menuAvailable() || TheMessageStream == nullptr)
                        return;

                const Bool turningOn = !GXSinglePlayerCheat::allSidesBuildInstantly();
                GameMessage *msg = TheMessageStream->appendMessage(GameMessage::MSG_GX_SINGLE_PLAYER_CHEAT);
                msg->appendIntegerArgument(GXSinglePlayerCheat::INSTANT_BUILD_ALL);
                showMessage(turningOn ? L"Instant Build for all players is ON"
                                      : L"Instant Build for all players is OFF");
        }

        void appendAscii(std::vector<jchar> &out, const char *text)
        {
                while (*text != '\0')
                        out.push_back((jchar)(unsigned char)*text++);
        }

        // WideChar is UTF-32 on Android; Java strings are UTF-16.
        void appendWide(std::vector<jchar> &out, const WideChar *text)
        {
                for (; text != nullptr && *text != 0; ++text)
                {
                        unsigned int cp = (unsigned int)*text;
                        if (cp == '\t' || cp == '\n')
                                cp = ' ';
                        if (cp > 0xFFFF && cp <= 0x10FFFF)
                        {
                                cp -= 0x10000;
                                out.push_back((jchar)(0xD800 + (cp >> 10)));
                                out.push_back((jchar)(0xDC00 + (cp & 0x3FF)));
                        }
                        else if (cp <= 0xFFFF)
                        {
                                out.push_back((jchar)cp);
                        }
                }
        }

        /// Send the diplomacy matrix to the overlay, one record per line:
        ///   "P<TAB>index<TAB>colour (ARGB hex)<TAB>1 if local else 0<TAB>name" for each side, then
        ///   "R<TAB>a<TAB>b<TAB>relationship of a towards b (0 enemy, 1 neutral, 2 ally)<TAB>1 if betrayed" for each pair,
        ///   "L<TAB>1 or 0" for the last-side-standing rule.
        void pushPlayers()
        {
                std::vector<jchar> payload;
                Player *local = ThePlayerList != nullptr ? ThePlayerList->getLocalPlayer() : nullptr;
                if (GXSinglePlayerCheat::menuAvailable() && local != nullptr)
                {
                        std::vector<Player *> sides;
                        for (Int i = 0; i < ThePlayerList->getPlayerCount(); ++i)
                        {
                                Player *player = ThePlayerList->getNthPlayer(i);
                                if (GXSinglePlayerCheat::isDiplomacySide(player))
                                        sides.push_back(player);
                        }
                        char line[96];
                        for (size_t i = 0; i < sides.size(); ++i)
                        {
                                snprintf(line, sizeof(line), "P\t%d\t%08X\t%d\t", (int)sides[i]->getPlayerIndex(),
                                        (unsigned int)sides[i]->getPlayerColor(), sides[i] == local ? 1 : 0);
                                appendAscii(payload, line);
                                appendWide(payload, sides[i]->getPlayerDisplayName().str());
                                appendAscii(payload, "\n");
                        }
                        for (size_t a = 0; a < sides.size(); ++a)
                        {
                                for (size_t b = 0; b < sides.size(); ++b)
                                {
                                        if (a == b)
                                                continue;
                                        snprintf(line, sizeof(line), "R\t%d\t%d\t%d\t%d\n", (int)sides[a]->getPlayerIndex(),
                                                (int)sides[b]->getPlayerIndex(),
                                                (int)sides[a]->getRelationship(sides[b]->getDefaultTeam()),
                                                GXSinglePlayerCheat::isBetrayed(sides[a]->getPlayerIndex(), sides[b]->getPlayerIndex()) ? 1 : 0);
                                        appendAscii(payload, line);
                                }
                        }
                        snprintf(line, sizeof(line), "L\t%d\n",
                                GXSinglePlayerCheat::diplomacyState().lastManStanding ? 1 : 0);
                        appendAscii(payload, line);
                }

                JNIEnv* jni = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
                if (jni == nullptr)
                        return;
                const jchar none = 0;
                jstring text = jni->NewString(payload.empty() ? &none : &payload[0], (jsize)payload.size());
                if (text == nullptr)
                {
                        jni->ExceptionClear();
                        return;
                }
                jvalue args[1];
                args[0].l = text;
                callActivity("setCheatOverlayPlayers", "(Ljava/lang/String;)V", args);
                jni->DeleteLocalRef(text);
        }

        void setDiplomacy(int indexA, int indexB, bool ally)
        {
                if (!GXSinglePlayerCheat::menuAvailable() || TheMessageStream == nullptr || ThePlayerList == nullptr)
                        return;

                const Int count = ThePlayerList->getPlayerCount();
                if (indexA < 0 || indexA >= count || indexB < 0 || indexB >= count || indexA == indexB)
                        return;
                Player *sideA = ThePlayerList->getNthPlayer(indexA);
                Player *sideB = ThePlayerList->getNthPlayer(indexB);
                if (!GXSinglePlayerCheat::isDiplomacySide(sideA) || !GXSinglePlayerCheat::isDiplomacySide(sideB))
                        return;

                if (ally && GXSinglePlayerCheat::isBetrayed(indexA, indexB))
                {
                        showMessage(L"Diplomacy: a betrayal cannot be forgiven, these sides stay enemies");
                        return;
                }

                GameMessage *msg = TheMessageStream->appendMessage(GameMessage::MSG_GX_SINGLE_PLAYER_CHEAT);
                msg->appendIntegerArgument(GXSinglePlayerCheat::SET_DIPLOMACY);
                msg->appendIntegerArgument(indexA);
                msg->appendIntegerArgument(indexB);
                msg->appendIntegerArgument(ally ? ALLIES : ENEMIES);

                UnicodeString text(L"Diplomacy: ");
                text.concat(sideA->getPlayerDisplayName());
                text.concat(L" and ");
                text.concat(sideB->getPlayerDisplayName());
                text.concat(ally ? L" are now allies" : L" are now enemies");
                if (TheInGameUI != nullptr)
                        TheInGameUI->messageNoFormat(text);
        }

        void setLastManStanding(bool on)
        {
                if (!GXSinglePlayerCheat::menuAvailable() || TheMessageStream == nullptr)
                        return;
                GameMessage *msg = TheMessageStream->appendMessage(GameMessage::MSG_GX_SINGLE_PLAYER_CHEAT);
                msg->appendIntegerArgument(GXSinglePlayerCheat::SET_LAST_MAN_STANDING);
                msg->appendIntegerArgument(on ? 1 : 0);
                showMessage(on ? L"Last side standing is ON: allies must fall too"
                               : L"Last side standing is OFF: an alliance can win together");
        }

        void executeCommand(int command)
        {
                if (TheGameLogic == nullptr || TheMessageStream == nullptr ||
                    TheGameLogic->isInMultiplayerGame())
                {
                        return;
                }

                if (command == INSTANT_BUILD_ALL_COMMAND)
                {
                        sendInstantBuildAll();
                        return;
                }
                if (command == PLAYERS_REQUEST)
                {
                        pushPlayers();
                        return;
                }
                if (command == LAST_MAN_STANDING_OFF || command == LAST_MAN_STANDING_ON)
                {
                        setLastManStanding(command == LAST_MAN_STANDING_ON);
                        return;
                }
                if (command >= DIPLOMACY_BASE && command < DIPLOMACY_END)
                {
                        const int code = command - DIPLOMACY_BASE;
                        const int pair = code / 2;
                        setDiplomacy(pair / MAX_PLAYER_COUNT, pair % MAX_PLAYER_COUNT, (code % 2) == 1);
                        return;
                }

                GameMessage::Type messageType;

                switch (command)
                {
                        case 0: messageType = GameMessage::MSG_CHEAT_TOGGLE_SPECIAL_POWER_DELAYS; break;
                        case 1: messageType = GameMessage::MSG_CHEAT_SWITCH_TEAMS; break;
                        case 2: messageType = GameMessage::MSG_CHEAT_TOGGLE_HAND_OF_GOD_MODE; break;
                        case 3: messageType = GameMessage::MSG_CHEAT_INSTANT_BUILD; break;
                        case 4: messageType = GameMessage::MSG_CHEAT_DESHROUD; break;
                        case 5: messageType = GameMessage::MSG_CHEAT_ADD_CASH; break;
                        case 6: messageType = GameMessage::MSG_CHEAT_GIVE_ALL_SCIENCES; break;
                        case 7: messageType = GameMessage::MSG_CHEAT_GIVE_SCIENCEPURCHASEPOINTS; break;
                        case 8: messageType = GameMessage::MSG_CHEAT_SHOW_HEALTH; break;
                        case 9: messageType = GameMessage::MSG_CHEAT_TOGGLE_MESSAGE_TEXT; break;
                        default: return;
                }

                TheMessageStream->appendMessage(messageType);
        }
#endif
}

namespace AndroidCheatOverlay
{
        void enqueueCommand(int command)
        {
                const bool classic = command >= 0 && command <= 10;
                const bool players = command >= 100 && command <= 102;
                const bool diplomacy = command >= 200 && command < 200 + 16 * 16 * 2;
                if (!classic && !players && !diplomacy)
                        return;

                std::lock_guard<std::mutex> lock(s_commandMutex);
                s_pendingCommands.push_back(command);
        }

        void pump()
        {
                updateVisibility();

                std::deque<int> commands;
                {
                        std::lock_guard<std::mutex> lock(s_commandMutex);
                        commands.swap(s_pendingCommands);
                }
#if defined(RTS_ZEROHOUR)
                for (int command : commands)
                        executeCommand(command);
#endif
        }
}

#endif // _ALLOW_DEBUG_CHEATS_IN_RELEASE

extern "C" JNIEXPORT jboolean JNICALL
Java_com_generalsx_zerohour_GeneralsZHActivity_nativeCheatOverlayEnabled(
        JNIEnv*, jclass)
{
#if defined(_ALLOW_DEBUG_CHEATS_IN_RELEASE)
        return JNI_TRUE;
#else
        return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_generalsx_zerohour_GeneralsZHActivity_nativeCheatOverlayCommand(
        JNIEnv*, jclass, jint command)
{
#if defined(_ALLOW_DEBUG_CHEATS_IN_RELEASE)
        AndroidCheatOverlay::enqueueCommand(static_cast<int>(command));
#else
        (void)command;
#endif
}

#endif // __ANDROID__
