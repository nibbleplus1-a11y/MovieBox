import React from 'react';
import {
  View,
  Text,
  TouchableOpacity,
  TouchableWithoutFeedback,
  Modal,
  ScrollView,
  StyleSheet,
  Dimensions,
  ActivityIndicator,
  Switch,
  TextInput,
} from 'react-native';
import Ionicons from '@expo/vector-icons/Ionicons';
import type { EdgeInsets } from 'react-native-safe-area-context';
import { StreamSource, FallbackServer } from '../../services/api';
import { BottomSheetType, SeasonData, EpisodeData, SubtitleItem, InStreamAudioTrack } from '../../hooks/usePlayerState';

interface PlayerBottomSheetProps {
  bottomSheet: BottomSheetType;
  insets: EdgeInsets;
  isFullscreen?: boolean;
  dubsList: Array<{ subject_id: string; lang_name: string }>;
  currentId: string;
  playableStreams: StreamSource[];
  activeStream: StreamSource | null;
  useIframe: boolean;
  selectedServer: string;
  fallbackServers: FallbackServer[];
  playbackSpeed: number;
  seasonsData: SeasonData[];
  sheetSeason: number;
  currentSeason: number;
  currentEpisode: number;
  sheetSeasonEpisodes: EpisodeData[];
  subtitlesList?: SubtitleItem[];
  activeSubtitle?: SubtitleItem | null;
  isSearchingOnlineSubs?: boolean;
  subOffsetSec?: number;
  subSdhFilter?: boolean;
  autoplayNext?: boolean;
  duration?: number;
  inStreamAudioTracks?: InStreamAudioTrack[];
  activeAudioTrackIndex?: number;
  isAudioDescriptionEnabled?: boolean;
  onToggleAudioDescription?: (enabled: boolean) => void;
  onClose: () => void;
  onSwitchDub: (dubId: string, dubName: string) => void;
  onSwitchAudioTrack?: (index: number) => void;
  onSwitchQuality: (stream: StreamSource) => void;
  onChangeSpeed: (speed: number) => void;
  onSwitchServer: (serverId: string) => void;
  onSwitchEpisode: (season: number, episode: number) => void;
  onSetSheetSeason: (season: number) => void;
  onSelectSubtitle?: (sub: SubtitleItem | null) => void;
  onSearchOnlineSubs?: () => void;
  onAdjustSubOffset?: (delta: number) => void;
  onToggleSubSdhFilter?: () => void;
  onToggleAutoplayNext?: () => void;
  onRestartFromStart?: () => void;
  onJumpToTime?: (seconds: number) => void;
}

export const PlayerBottomSheet: React.FC<PlayerBottomSheetProps> = ({
  bottomSheet,
  insets,
  isFullscreen = false,
  dubsList,
  currentId,
  playableStreams,
  activeStream,
  useIframe,
  selectedServer,
  fallbackServers,
  playbackSpeed,
  seasonsData,
  sheetSeason,
  currentSeason,
  currentEpisode,
  sheetSeasonEpisodes,
  subtitlesList = [],
  activeSubtitle = null,
  isSearchingOnlineSubs = false,
  subOffsetSec = 0,
  subSdhFilter = false,
  autoplayNext = true,
  duration = 0,
  inStreamAudioTracks = [],
  activeAudioTrackIndex = 0,
  isAudioDescriptionEnabled = false,
  onToggleAudioDescription,
  onClose,
  onSwitchDub,
  onSwitchAudioTrack,
  onSwitchQuality,
  onChangeSpeed,
  onSwitchServer,
  onSwitchEpisode,
  onSetSheetSeason,
  onSelectSubtitle,
  onSearchOnlineSubs,
  onAdjustSubOffset,
  onToggleSubSdhFilter,
  onToggleAutoplayNext,
  onRestartFromStart,
  onJumpToTime,
}) => {
  const [jumpText, setJumpText] = React.useState('');
  const [jumpErr, setJumpErr] = React.useState('');
  const parseJump = (raw: string): number => {
    const clean = raw.trim();
    if (!clean) return NaN;
    if (/^\d+(?:\.\d+)?$/.test(clean)) return Number(clean);
    const parts = clean.split(':').map((p) => Number(p.trim()));
    if (parts.some((n) => !Number.isFinite(n) || n < 0)) return NaN;
    if (parts.length === 2) return parts[0] * 60 + parts[1];
    if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
    return NaN;
  };
  const handleJumpSubmit = () => {
    const sec = parseJump(jumpText);
    if (!Number.isFinite(sec) || sec < 0) {
      setJumpErr('Use 12:30, 1:05:20, or seconds');
      return;
    }
    setJumpErr('');
    setJumpText('');
    onJumpToTime && onJumpToTime(sec);
  };
  const windowHeight = Dimensions.get('window').height;
  // Dynamic height ensures flex child never collapses in landscape fullscreen or portrait
  const sheetHeight = isFullscreen
    ? Math.min(windowHeight * 0.90, 390)
    : Math.min(windowHeight * 0.72, 540);

  // Fallback to first available season's episodes if selection failed
  const effectiveEpisodes =
    sheetSeasonEpisodes.length > 0
      ? sheetSeasonEpisodes
      : (seasonsData[0]?.episodes || []);

  return (
    <Modal
      visible={bottomSheet !== 'none'}
      transparent
      animationType="slide"
      onRequestClose={onClose}
    >
      <TouchableWithoutFeedback onPress={onClose}>
        <View style={styles.modalBackdrop}>
          <TouchableWithoutFeedback>
            <View
              style={[
                styles.bottomSheet,
                { height: sheetHeight, paddingBottom: insets.bottom + 16 },
              ]}
            >
              {/* Drag handle */}
              <View style={styles.sheetHandle} />

              {/* Header */}
              <View style={styles.bottomSheetHeader}>
                <View style={styles.sheetHeaderLeft}>
                  {bottomSheet === 'audio' && (
                    <Ionicons name="volume-high" size={18} color="#e50914" />
                  )}
                  {bottomSheet === 'quality' && (
                    <Ionicons name="flash" size={18} color="#e50914" />
                  )}
                  {bottomSheet === 'speed' && (
                    <Ionicons name="speedometer" size={18} color="#e50914" />
                  )}
                  {bottomSheet === 'servers' && (
                    <Ionicons name="cloud" size={18} color="#e50914" />
                  )}
                  {bottomSheet === 'episodes' && (
                    <Ionicons name="list" size={18} color="#e50914" />
                  )}
                  {bottomSheet === 'subtitles' && (
                    <Ionicons name="chatbox-ellipses" size={18} color="#e50914" />
                  )}
                  <Text style={styles.bottomSheetTitle}>
                    {bottomSheet === 'audio' && 'Audio Languages & Dubs'}
                    {bottomSheet === 'quality' && 'Video Quality'}
                    {bottomSheet === 'speed' && 'Playback Speed'}
                    {bottomSheet === 'servers' && 'Video Source'}
                    {bottomSheet === 'episodes' && 'TV Show Episodes'}
                    {bottomSheet === 'subtitles' && 'Subtitles & Captions'}
                  </Text>
                </View>
                <TouchableOpacity onPress={onClose} style={styles.modalCloseBtn}>
                  <Ionicons name="close" size={16} color="#fff" />
                </TouchableOpacity>
              </View>

              {/* AUDIO TRACKS & DUBS LIST */}
              {bottomSheet === 'audio' && (
                <ScrollView style={styles.sheetList} contentContainerStyle={{ paddingBottom: 20 }}>
                  {/* AUDIO DESCRIPTION TOGGLE CARD */}
                  <View style={styles.adToggleCard}>
                    <View style={styles.adToggleLeft}>
                      <View style={styles.adBadgeRow}>
                        <Ionicons
                          name="mic-outline"
                          size={16}
                          color={isAudioDescriptionEnabled ? '#f59e0b' : '#38bdf8'}
                        />
                        <Text style={styles.adToggleTitle}>Audio Description (AD)</Text>
                        <View style={[
                          styles.adStatusPill,
                          { backgroundColor: isAudioDescriptionEnabled ? 'rgba(245, 158, 11, 0.15)' : 'rgba(56, 189, 248, 0.15)' }
                        ]}>
                          <Text style={[
                            styles.adStatusText,
                            { color: isAudioDescriptionEnabled ? '#f59e0b' : '#38bdf8' }
                          ]}>
                            {isAudioDescriptionEnabled ? 'ON' : 'OFF'}
                          </Text>
                        </View>
                      </View>
                      <Text style={styles.adToggleSub}>
                        {isAudioDescriptionEnabled
                          ? 'Narrating scenes & on-screen actions is active'
                          : 'Clean original dialogue & soundtrack without narration'}
                      </Text>
                    </View>
                    <Switch
                      value={isAudioDescriptionEnabled}
                      onValueChange={(val) => onToggleAudioDescription && onToggleAudioDescription(val)}
                      trackColor={{ false: '#334155', true: '#e50914' }}
                      thumbColor="#ffffff"
                    />
                  </View>

                  {inStreamAudioTracks && inStreamAudioTracks.length > 0 && (
                    <View style={{ marginBottom: 16 }}>
                      <Text style={styles.sectionHeader}>STREAM AUDIO TRACKS</Text>
                      {inStreamAudioTracks.map((tr) => {
                        const isSel = activeAudioTrackIndex === tr.id;
                        return (
                          <TouchableOpacity
                            key={tr.id}
                            style={[styles.sheetRow, isSel && styles.sheetRowSelected]}
                            onPress={() => onSwitchAudioTrack && onSwitchAudioTrack(tr.id)}
                          >
                            <Ionicons
                              name="volume-high"
                              size={18}
                              color={isSel ? '#e50914' : '#64748b'}
                              style={{ marginRight: 12 }}
                            />
                            <View style={{ flex: 1 }}>
                              <Text style={[styles.sheetRowText, isSel && styles.sheetRowTextSelected]}>
                                {tr.name}
                              </Text>
                              {tr.isDescriptive && (
                                <Text style={{ color: '#f59e0b', fontSize: 11, fontWeight: '600', marginTop: 2 }}>
                                  🎙 Audio Description Track
                                </Text>
                              )}
                            </View>
                            {isSel && (
                              <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                            )}
                          </TouchableOpacity>
                        );
                      })}
                    </View>
                  )}

                  {dubsList.length > 0 && inStreamAudioTracks && inStreamAudioTracks.length > 0 && (
                    <Text style={styles.sectionHeader}>MULTI-LANGUAGE DUBS</Text>
                  )}

                  {dubsList.length > 0 ? (
                    dubsList.map((dub) => {
                      const isSelected = dub.subject_id === currentId;
                      const dubLabel = dub.lang_name || (dub as any).language || 'Audio Track';
                      return (
                        <TouchableOpacity
                          key={dub.subject_id}
                          style={[styles.sheetRow, isSelected && styles.sheetRowSelected]}
                          onPress={() => onSwitchDub(dub.subject_id, dubLabel)}
                        >
                          <Ionicons
                            name="volume-high-outline"
                            size={18}
                            color={isSelected ? '#e50914' : '#64748b'}
                            style={{ marginRight: 12 }}
                          />
                          <Text
                            style={[
                              styles.sheetRowText,
                              isSelected && styles.sheetRowTextSelected,
                            ]}
                          >
                            {dubLabel}
                          </Text>
                          {isSelected && (
                            <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                          )}
                        </TouchableOpacity>
                      );
                    })
                  ) : (!inStreamAudioTracks || inStreamAudioTracks.length === 0) ? (
                    <View style={[styles.sheetRow, styles.sheetRowSelected]}>
                      <Ionicons
                        name="volume-high-outline"
                        size={18}
                        color="#e50914"
                        style={{ marginRight: 12 }}
                      />
                      <Text style={[styles.sheetRowText, styles.sheetRowTextSelected]}>
                        Original Audio Track
                      </Text>
                      <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                    </View>
                  ) : null}
                </ScrollView>
              )}

              {/* QUALITY LIST */}
              {bottomSheet === 'quality' && (
                <ScrollView style={styles.sheetList} contentContainerStyle={{ paddingBottom: 20 }}>
                  {playableStreams.map((s, i) => {
                    const isSelected = !useIframe && activeStream?.url === s.url;
                    return (
                      <TouchableOpacity
                        key={s.url || i}
                        style={[styles.sheetRow, isSelected && styles.sheetRowSelected]}
                        onPress={() => onSwitchQuality(s)}
                      >
                        <Ionicons
                          name="flash-outline"
                          size={18}
                          color={isSelected ? '#e50914' : '#64748b'}
                          style={{ marginRight: 12 }}
                        />
                        <Text
                          style={[
                            styles.sheetRowText,
                            isSelected && styles.sheetRowTextSelected,
                          ]}
                        >
                          {s.quality} {s.size_mb ? `(~${s.size_mb} MB)` : ''}
                        </Text>
                        {isSelected && (
                          <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                        )}
                      </TouchableOpacity>
                    );
                  })}
                </ScrollView>
              )}

              {/* SPEED, START OVER, JUMP & AUTO-NEXT */}
              {bottomSheet === 'speed' && (
                <ScrollView style={styles.sheetList} contentContainerStyle={{ paddingBottom: 24 }}>
                  {(onRestartFromStart || onJumpToTime || onToggleAutoplayNext) && (
                    <View style={styles.quickActionCard}>
                      <Text style={styles.sectionHeader}>PLAYBACK TOOLS</Text>
                      <View style={styles.quickActionRow}>
                        {onRestartFromStart && (
                          <TouchableOpacity style={styles.quickToolBtn} onPress={onRestartFromStart}>
                            <Ionicons name="refresh" size={16} color="#fff" />
                            <Text style={styles.quickToolText}>Start Over</Text>
                          </TouchableOpacity>
                        )}
                        {onToggleAutoplayNext && (
                          <TouchableOpacity
                            style={[styles.quickToolBtn, autoplayNext && styles.quickToolBtnActive]}
                            onPress={onToggleAutoplayNext}
                          >
                            <Ionicons name="play-skip-forward" size={16} color={autoplayNext ? '#e50914' : '#cbd5e1'} />
                            <Text style={styles.quickToolText}>Auto-Next: {autoplayNext ? 'On' : 'Off'}</Text>
                          </TouchableOpacity>
                        )}
                      </View>
                      {onJumpToTime && (
                        <View style={{ marginTop: 10 }}>
                          <View style={styles.jumpInputRow}>
                            <TextInput
                              value={jumpText}
                              onChangeText={(t) => { setJumpText(t); if (jumpErr) setJumpErr(''); }}
                              placeholder={duration > 0 ? 'Jump to e.g. 12:30 or 1:05:20' : 'Jump to mm:ss or hh:mm:ss'}
                              placeholderTextColor="#64748b"
                              style={styles.jumpInput}
                              keyboardType="numbers-and-punctuation"
                              returnKeyType="go"
                              onSubmitEditing={handleJumpSubmit}
                            />
                            <TouchableOpacity style={styles.jumpGoBtn} onPress={handleJumpSubmit}>
                              <Text style={styles.jumpGoText}>Go</Text>
                            </TouchableOpacity>
                          </View>
                          {jumpErr ? <Text style={styles.jumpErrText}>{jumpErr}</Text> : null}
                        </View>
                      )}
                    </View>
                  )}
                  <Text style={styles.sectionHeader}>SPEED</Text>
                  {[0.5, 0.75, 1.0, 1.25, 1.5, 2.0].map((sp) => {
                    const isSelected = playbackSpeed === sp;
                    return (
                      <TouchableOpacity
                        key={sp}
                        style={[styles.sheetRow, isSelected && styles.sheetRowSelected]}
                        onPress={() => onChangeSpeed(sp)}
                      >
                        <Ionicons
                          name="speedometer-outline"
                          size={18}
                          color={isSelected ? '#e50914' : '#64748b'}
                          style={{ marginRight: 12 }}
                        />
                        <Text
                          style={[
                            styles.sheetRowText,
                            isSelected && styles.sheetRowTextSelected,
                          ]}
                        >
                          {sp === 1.0 ? '1.0× Normal' : `${sp}×`}
                        </Text>
                        {isSelected && (
                          <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                        )}
                      </TouchableOpacity>
                    );
                  })}
                </ScrollView>
              )}

              {/* SERVERS LIST */}
              {bottomSheet === 'servers' && (
                <ScrollView style={styles.sheetList} contentContainerStyle={{ paddingBottom: 20 }}>
                  <TouchableOpacity
                    style={[
                      styles.sheetRow,
                      !useIframe && styles.sheetRowSelected,
                      playableStreams.length === 0 && { opacity: 0.7 }
                    ]}
                    onPress={() => onSwitchServer('direct')}
                  >
                    <Ionicons
                      name="flash-outline"
                      size={18}
                      color={!useIframe ? '#e50914' : (playableStreams.length === 0 ? '#475569' : '#64748b')}
                      style={{ marginRight: 12 }}
                    />
                    <View style={{ flex: 1 }}>
                      <Text
                        style={[
                          styles.sheetRowText,
                          !useIframe && styles.sheetRowTextSelected,
                        ]}
                      >
                        ⚡ Standard Player (Recommended)
                      </Text>
                      <Text style={[styles.sheetRowSub, { color: '#10b981' }]}>
                        Fastest · Works Best for Most Videos
                      </Text>
                    </View>
                    {!useIframe && (
                      <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                    )}
                  </TouchableOpacity>
                  {fallbackServers.map((srv) => {
                    const isSelected = useIframe && selectedServer === srv.id;
                    return (
                      <TouchableOpacity
                        key={srv.id}
                        style={[styles.sheetRow, isSelected && styles.sheetRowSelected]}
                        onPress={() => onSwitchServer(srv.id)}
                      >
                        <Ionicons
                          name="cloud-outline"
                          size={18}
                          color={isSelected ? '#e50914' : '#64748b'}
                          style={{ marginRight: 12 }}
                        />
                        <View style={{ flex: 1 }}>
                          <Text
                            style={[
                              styles.sheetRowText,
                              isSelected && styles.sheetRowTextSelected,
                            ]}
                          >
                            {srv.name}
                          </Text>
                          <Text style={styles.sheetRowSub}>Backup Source</Text>
                        </View>
                        {isSelected && (
                          <Ionicons name="checkmark-circle" size={20} color="#e50914" />
                        )}
                      </TouchableOpacity>
                    );
                  })}
                </ScrollView>
              )}

              {/* SUBTITLES LIST & ONLINE SEARCH */}
              {bottomSheet === 'subtitles' && (
                <View style={{ flex: 1 }}>
                  {(onAdjustSubOffset || onToggleSubSdhFilter) && (
                    <View style={styles.subPrefsRow}>
                      {onAdjustSubOffset && (
                        <View style={styles.subOffsetControls}>
                          <Text style={styles.subPrefLabel}>Sync</Text>
                          <TouchableOpacity style={styles.subStepBtn} onPress={() => onAdjustSubOffset(-0.5)}>
                            <Text style={styles.subStepText}>−0.5s</Text>
                          </TouchableOpacity>
                          <Text style={styles.subOffsetValue}>
                            {subOffsetSec > 0 ? `+${subOffsetSec.toFixed(1)}s` : `${subOffsetSec.toFixed(1)}s`}
                          </Text>
                          <TouchableOpacity style={styles.subStepBtn} onPress={() => onAdjustSubOffset(0.5)}>
                            <Text style={styles.subStepText}>+0.5s</Text>
                          </TouchableOpacity>
                        </View>
                      )}
                      {onToggleSubSdhFilter && (
                        <TouchableOpacity
                          style={[styles.subSdhBtn, subSdhFilter && styles.subSdhBtnActive]}
                          onPress={onToggleSubSdhFilter}
                        >
                          <Text style={styles.subStepText}>Clean SDH: {subSdhFilter ? 'On' : 'Off'}</Text>
                        </TouchableOpacity>
                      )}
                    </View>
                  )}
                  {onSearchOnlineSubs && (
                    <View style={styles.subSearchHeader}>
                      <TouchableOpacity
                        style={[styles.onlineSubSearchBtn, isSearchingOnlineSubs && { opacity: 0.7 }]}
                        onPress={onSearchOnlineSubs}
                        disabled={isSearchingOnlineSubs}
                        activeOpacity={0.8}
                      >
                        {isSearchingOnlineSubs ? (
                          <ActivityIndicator size="small" color="#fff" style={{ marginRight: 8 }} />
                        ) : (
                          <Ionicons name="search" size={16} color="#fff" style={{ marginRight: 8 }} />
                        )}
                        <Text style={styles.onlineSubSearchText}>
                          {isSearchingOnlineSubs ? 'Searching OpenSubtitles…' : 'Search Online Subtitles'}
                        </Text>
                      </TouchableOpacity>
                    </View>
                  )}

                  <ScrollView style={styles.sheetList} contentContainerStyle={{ paddingBottom: 24 }}>
                    {/* Off option */}
                    <TouchableOpacity
                      style={[styles.sheetRow, !activeSubtitle && styles.sheetRowSelected]}
                      onPress={() => onSelectSubtitle && onSelectSubtitle(null)}
                    >
                      <Ionicons
                        name="close-circle-outline"
                        size={18}
                        color={!activeSubtitle ? '#e50914' : '#64748b'}
                        style={{ marginRight: 12 }}
                      />
                      <Text style={[styles.sheetRowText, !activeSubtitle && styles.sheetRowTextSelected]}>
                        Off (No Subtitles)
                      </Text>
                      {!activeSubtitle && <Ionicons name="checkmark-circle" size={20} color="#e50914" />}
                    </TouchableOpacity>

                    {/* Available tracks */}
                    {subtitlesList && subtitlesList.length > 0 ? (
                      subtitlesList.map((sub, idx) => {
                        const isSelected = activeSubtitle?.id === sub.id;
                        return (
                          <TouchableOpacity
                            key={sub.id || idx}
                            style={[styles.sheetRow, isSelected && styles.sheetRowSelected]}
                            onPress={() => onSelectSubtitle && onSelectSubtitle(sub)}
                          >
                            <Ionicons
                              name={sub.isOnline ? "cloud-download-outline" : "chatbox-ellipses-outline"}
                              size={18}
                              color={isSelected ? '#e50914' : '#64748b'}
                              style={{ marginRight: 12 }}
                            />
                            <View style={{ flex: 1 }}>
                              <Text style={[styles.sheetRowText, isSelected && styles.sheetRowTextSelected]}>
                                {sub.language}
                              </Text>
                              {sub.isOnline && (
                                <Text style={styles.sheetRowSub}>Auto-Matched Online Subtitle</Text>
                              )}
                            </View>
                            {isSelected && <Ionicons name="checkmark-circle" size={20} color="#e50914" />}
                          </TouchableOpacity>
                        );
                      })
                    ) : (
                      <View style={styles.sheetEmptyBox}>
                        <Ionicons name="chatbubble-outline" size={32} color="#3f3f46" />
                        <Text style={styles.sheetEmptyText}>No official subtitles loaded.</Text>
                        <Text style={styles.sheetRowSub}>Tap 'Search Online Subtitles' above to find SRT files.</Text>
                      </View>
                    )}
                  </ScrollView>
                </View>
              )}

              {/* EPISODES — with season tabs & scrollable list */}
              {bottomSheet === 'episodes' && (
                <View style={{ flex: 1 }}>
                  {seasonsData.length > 1 && (
                    <ScrollView
                      horizontal
                      showsHorizontalScrollIndicator={false}
                      contentContainerStyle={styles.seasonTabsRow}
                      style={styles.seasonTabsScroll}
                    >
                      {seasonsData.map((s) => {
                        const isActive = Number(s.season) === Number(sheetSeason);
                        return (
                          <TouchableOpacity
                            key={s.season}
                            style={[styles.seasonTab, isActive && styles.seasonTabActive]}
                            onPress={() => onSetSheetSeason(s.season)}
                          >
                            <Text
                              style={[
                                styles.seasonTabText,
                                isActive && styles.seasonTabTextActive,
                              ]}
                            >
                              Season {s.season}
                            </Text>
                          </TouchableOpacity>
                        );
                      })}
                    </ScrollView>
                  )}
                  <ScrollView
                    style={styles.sheetList}
                    contentContainerStyle={{ paddingBottom: 30 }}
                    showsVerticalScrollIndicator={true}
                    nestedScrollEnabled={true}
                  >
                    {effectiveEpisodes.length > 0 ? (
                      effectiveEpisodes.map((ep) => {
                        const isCurrent =
                          Number(ep.episode) === Number(currentEpisode) &&
                          Number(sheetSeason) === Number(currentSeason);
                        return (
                          <TouchableOpacity
                            key={ep.episode}
                            style={[styles.sheetRow, isCurrent && styles.sheetRowSelected]}
                            onPress={() => onSwitchEpisode(sheetSeason, ep.episode)}
                          >
                            <View style={styles.epRowLeft}>
                              <Text style={styles.epNumber}>{ep.episode}</Text>
                              <Text
                                style={[
                                  styles.sheetRowText,
                                  isCurrent && styles.sheetRowTextSelected,
                                ]}
                                numberOfLines={2}
                              >
                                {ep.title || `Episode ${ep.episode}`}
                              </Text>
                            </View>
                            {isCurrent && (
                              <Ionicons name="play-circle" size={22} color="#e50914" />
                            )}
                          </TouchableOpacity>
                        );
                      })
                    ) : (
                      <View style={styles.sheetEmptyBox}>
                        <Ionicons name="film-outline" size={36} color="#3f3f46" />
                        <Text style={styles.sheetEmptyText}>No episodes found.</Text>
                      </View>
                    )}
                  </ScrollView>
                </View>
              )}
            </View>
          </TouchableWithoutFeedback>
        </View>
      </TouchableWithoutFeedback>
    </Modal>
  );
};

const styles = StyleSheet.create({
  modalBackdrop: {
    flex: 1,
    backgroundColor: 'rgba(0,0,0,0.72)',
    justifyContent: 'flex-end',
  },
  bottomSheet: {
    backgroundColor: '#12141c',
    borderTopLeftRadius: 20,
    borderTopRightRadius: 20,
    paddingTop: 12,
    paddingHorizontal: 16,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.08)',
  },
  sheetHandle: {
    alignSelf: 'center',
    width: 38,
    height: 4,
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.18)',
    marginBottom: 12,
  },
  bottomSheetHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingBottom: 12,
    borderBottomWidth: 1,
    borderBottomColor: 'rgba(255,255,255,0.07)',
  },
  sheetHeaderLeft: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  bottomSheetTitle: { color: '#fff', fontSize: 15, fontWeight: '800' },
  modalCloseBtn: {
    width: 30,
    height: 30,
    borderRadius: 15,
    backgroundColor: '#262938',
    alignItems: 'center',
    justifyContent: 'center',
  },
  sheetList: { flex: 1, paddingVertical: 6 },
  sheetRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 13,
    paddingHorizontal: 12,
    borderRadius: 10,
    marginBottom: 2,
  },
  sheetRowSelected: { backgroundColor: 'rgba(229,9,20,0.1)' },
  sheetRowText: { color: '#cbd5e1', fontSize: 14, fontWeight: '600', flex: 1 },
  sheetRowTextSelected: { color: '#e50914', fontWeight: '800' },
  sheetRowSub: { color: '#52525b', fontSize: 11, marginTop: 2 },
  sheetEmptyBox: { padding: 32, alignItems: 'center', gap: 10 },
  sheetEmptyText: { color: '#52525b', fontSize: 13 },
  seasonTabsScroll: { marginVertical: 8, maxHeight: 42 },
  seasonTabsRow: { gap: 8, paddingHorizontal: 2 },
  seasonTab: {
    paddingHorizontal: 14,
    paddingVertical: 6,
    borderRadius: 20,
    backgroundColor: '#1e2030',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.08)',
    justifyContent: 'center',
  },
  seasonTabActive: { backgroundColor: '#e50914', borderColor: '#e50914' },
  seasonTabText: { color: '#94a3b8', fontSize: 13, fontWeight: '700' },
  seasonTabTextActive: { color: '#fff' },
  epRowLeft: { flexDirection: 'row', alignItems: 'center', gap: 10, flex: 1 },
  epNumber: {
    color: '#e50914',
    fontSize: 13,
    fontWeight: '800',
    minWidth: 24,
    textAlign: 'center',
  },
  subSearchHeader: {
    paddingVertical: 10,
    borderBottomWidth: 1,
    borderBottomColor: 'rgba(255,255,255,0.06)',
    marginBottom: 6,
  },
  onlineSubSearchBtn: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#e50914',
    paddingVertical: 9,
    paddingHorizontal: 16,
    borderRadius: 10,
  },
  onlineSubSearchText: {
    color: '#fff',
    fontSize: 13,
    fontWeight: '700',
  },
  adToggleCard: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    backgroundColor: '#161926',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
    borderRadius: 12,
    padding: 14,
    marginBottom: 16,
  },
  adToggleLeft: {
    flex: 1,
    marginRight: 12,
  },
  adBadgeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    marginBottom: 4,
  },
  adToggleTitle: {
    color: '#fff',
    fontSize: 14,
    fontWeight: '700',
  },
  adStatusPill: {
    paddingHorizontal: 6,
    paddingVertical: 2,
    borderRadius: 4,
  },
  adStatusText: {
    fontSize: 10,
    fontWeight: '800',
    letterSpacing: 0.5,
  },
  adToggleSub: {
    color: '#94a3b8',
    fontSize: 11,
    lineHeight: 15,
  },
  sectionHeader: {
    fontSize: 11,
    fontWeight: '800',
    color: '#64748b',
    letterSpacing: 0.8,
    marginBottom: 8,
    marginTop: 4,
  },
  quickActionCard: {
    backgroundColor: 'rgba(255,255,255,0.04)',
    borderRadius: 12,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.08)',
    padding: 12,
    marginBottom: 10,
  },
  quickActionRow: { flexDirection: 'row', gap: 8 },
  quickToolBtn: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
    backgroundColor: '#1e2030',
    borderRadius: 10,
    paddingVertical: 10,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.08)',
  },
  quickToolBtnActive: {
    backgroundColor: 'rgba(229,9,20,0.14)',
    borderColor: 'rgba(229,9,20,0.45)',
  },
  quickToolText: { color: '#f8fafc', fontSize: 12, fontWeight: '700' },
  jumpInputRow: { flexDirection: 'row', gap: 8, alignItems: 'center' },
  jumpInput: {
    flex: 1,
    backgroundColor: '#0b0d14',
    color: '#fff',
    borderRadius: 10,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.12)',
    paddingHorizontal: 12,
    paddingVertical: 8,
    fontSize: 13,
  },
  jumpGoBtn: {
    backgroundColor: '#e50914',
    borderRadius: 10,
    paddingHorizontal: 16,
    paddingVertical: 10,
  },
  jumpGoText: { color: '#fff', fontWeight: '800', fontSize: 13 },
  jumpErrText: { color: '#f87171', fontSize: 11, marginTop: 4 },
  subPrefsRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
    paddingVertical: 8,
    borderBottomWidth: 1,
    borderBottomColor: 'rgba(255,255,255,0.08)',
    flexWrap: 'wrap',
  },
  subOffsetControls: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  subPrefLabel: { color: '#94a3b8', fontSize: 12, fontWeight: '700' },
  subOffsetValue: { color: '#fff', fontSize: 12, fontWeight: '800', minWidth: 38, textAlign: 'center' },
  subStepBtn: {
    backgroundColor: '#1e2030',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.12)',
    borderRadius: 8,
    paddingHorizontal: 8,
    paddingVertical: 5,
  },
  subStepText: { color: '#f8fafc', fontSize: 11, fontWeight: '700' },
  subSdhBtn: {
    backgroundColor: '#1e2030',
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.12)',
    borderRadius: 8,
    paddingHorizontal: 10,
    paddingVertical: 5,
  },
  subSdhBtnActive: {
    backgroundColor: 'rgba(229,9,20,0.2)',
    borderColor: 'rgba(229,9,20,0.5)',
  },
});
