import { Calendar, DateData } from 'react-native-calendars';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { View, Modal, Image, StyleSheet, TouchableOpacity, ScrollView, ActivityIndicator, Dimensions, Alert, Platform, StatusBar } from 'react-native';
import { AppText as Text } from '../components/AppTypography';
import { useState, useEffect, useContext, useMemo } from 'react';
import axios from 'axios';
import { Feather } from '@expo/vector-icons';
import { LinearGradient } from 'expo-linear-gradient';
import { EmployeeContext } from '../context/EmployeeContext';
import BottomNavBar from '../components/BottomNavBar';
import { buildApiUrl, withClientId } from '../lib/api';
import { useAppTheme } from '../context/AppThemeContext';

type AttendanceData = {
  date: string;
  attendanceStatus: string;
  dayStatus?: string;
  timeIn?: string;
  timeOut?: string;
  imageInBase64?: string;
  imageOutBase64?: string;
  location?: string;
  timoutReason?: string;
  missedTimes?: number;
};

type HolidayData = {
  id: number;
  clientId: number;
  holidayDate: string;
  holidayEndDate?: string;
  holidayName: string;
  holidayType: 'FULL' | 'HALF' | string;
};

type MarkedDate = {
  marked?: boolean;
  dotColor?: string;
  selectedDotColor?: string;
  selected?: boolean;
  selectedColor?: string;
  customStyles?: {
    container?: object;
    text?: object;
  };
};

type MarkedDates = {
  [date: string]: MarkedDate;
};

const { width } = Dimensions.get('window');
const attendanceColors = {
  present: '#15803d', absent: '#b91c1c', weekOff: '#fbcfe8',
  holiday: '#c084fc', missing: '#fbbf24', approvedCL: '#2dd4bf',
};
const tile = (backgroundColor: string, color = '#ffffff'): MarkedDate => ({
  customStyles: {
    container: { backgroundColor, borderRadius: 8, width: 34, height: 34,
      justifyContent: 'center', borderWidth: 1, borderColor: '#94a3b8' },
    text: { color, fontWeight: '600' },
  },
});

export default function EmployeeCalendar() {
  const { bottom } = useSafeAreaInsets();
  const [attendanceMarkedDates, setAttendanceMarkedDates] = useState<MarkedDates>({});
  const [holidayMarkedDates, setHolidayMarkedDates] = useState<MarkedDates>({});
  const [holidaysByDate, setHolidaysByDate] = useState<Record<string, HolidayData>>({});
  const [selectedDate, setSelectedDate] = useState<string | null>(null);
  const [attendanceData, setAttendanceData] = useState<AttendanceData | null>(null);
  const [selectedHoliday, setSelectedHoliday] = useState<HolidayData | null>(null);
  const [upcomingHolidays, setUpcomingHolidays] = useState<HolidayData[]>([]);
  const [activeTab, setActiveTab] = useState<'holidays' | 'attendance'>('attendance');
  const [unseenHoliday, setUnseenHoliday] = useState(false);
  const [modalVisible, setModalVisible] = useState(false);
  const [loading, setLoading] = useState(false);
  const { employee } = useContext(EmployeeContext);
  const { colors, isDark } = useAppTheme();
  const clientId = employee?.clientId;
  const employeeId = Number(employee?.id);
  const holidaySeenKey = `calendar-seen-holidays:${clientId}:${employeeId}`;
  const [isLoadingMonthly, setIsLoadingMonthly] = useState(false);
  
  const [isEmployeeReady, setIsEmployeeReady] = useState(false);

  const markedDates = useMemo<MarkedDates>(() => {
    const merged: MarkedDates = { ...attendanceMarkedDates };
    Object.entries(holidayMarkedDates).forEach(([date, mark]) => {
      merged[date] = mark;
    });
    return merged;
  }, [attendanceMarkedDates, holidayMarkedDates]);

  const normalizeDateKey = (raw?: string | null): string | null => {
    const value = String(raw || '').trim();
    if (!value) return null;
    if (/^\d{4}-\d{2}-\d{2}$/.test(value)) return value;
    const dmy = /^(\d{2})\/(\d{2})\/(\d{4})$/.exec(value);
    if (dmy) {
      return `${dmy[3]}-${dmy[2]}-${dmy[1]}`;
    }
    return null;
  };

  const toLocalDateKey = (date: Date): string => {
    const year = date.getFullYear();
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return `${year}-${month}-${day}`;
  };

  useEffect(() => {
    if (Number.isFinite(employeeId) && employeeId > 0) {
      setIsEmployeeReady(true);
      const today = new Date();
      fetchMonthlyAttendance(today.getMonth() + 1, today.getFullYear());
      fetchMonthlyHolidays(today.getMonth() + 1, today.getFullYear());
      fetchUpcomingHolidays();
    } else {
      setIsEmployeeReady(false);
    }
  }, [employeeId]);

  const fetchMonthlyAttendance = async (month: number, year: number) => {
    if (!Number.isFinite(employeeId) || employeeId <= 0) return;
    
    setIsLoadingMonthly(true);
    try {
      const url = buildApiUrl(`/api/attendance/monthly/${employeeId}/${year}/${String(month).padStart(2, '0')}`);
      
      const res = await axios.get(url, {
        timeout: 15000,
        headers: {
          'Content-Type': 'application/json',
        },
        params: withClientId({}, clientId),
      });
      
      const data = res.data;

      const marked: MarkedDates = {};
      
      if (Array.isArray(data)) {
        data.forEach((item: AttendanceData) => {
          if (!item.date) return;
          
          try {
            const formattedDate = normalizeDateKey(item.date);
            if (!formattedDate) return;
            
            const status = `${item.attendanceStatus || ''} ${item.dayStatus || ''}`.toLowerCase();
            if (/holiday/.test(status)) marked[formattedDate] = tile(attendanceColors.holiday, '#111827');
            else if (/week[ _-]*off/.test(status)) marked[formattedDate] = tile(attendanceColors.weekOff, '#111827');
            else if (/\bapproved\b/.test(status) && /casual leave|\bcl\b/.test(status)
              && !/pending|rejected|unapproved|not approved/.test(status)) {
              marked[formattedDate] = tile(attendanceColors.approvedCL, '#111827');
            }
            else if (item.timeIn && !item.timeOut) marked[formattedDate] = tile(attendanceColors.missing, '#111827');
            else if (/absent|\blop\b/.test(status)) marked[formattedDate] = tile(attendanceColors.absent);
            else if (/present|late/.test(status) || (item.timeIn && item.timeOut)) marked[formattedDate] = tile(attendanceColors.present);
          } catch (error) {
            console.error('Error processing date:', item.date, error);
          }
        });
      }
      
      setAttendanceMarkedDates(marked);
    } catch (err: any) {
      console.error('Error fetching monthly attendance:', err);
      setAttendanceMarkedDates({});
    } finally {
      setIsLoadingMonthly(false);
    }
  };

  const fetchMonthlyHolidays = async (month: number, year: number) => {
    if (!Number.isFinite(employeeId) || employeeId <= 0) return;

    try {
      const res = await axios.get(
        buildApiUrl(`/api/employee/holidays/monthly/${employeeId}/${year}/${month}`),
        {
          timeout: 10000,
          headers: {
            'Content-Type': 'application/json',
          },
          params: withClientId({}, clientId),
        }
      );

      const holidayList: HolidayData[] = Array.isArray(res.data) ? res.data : [];
      const holidayMap: Record<string, HolidayData> = {};
      const holidayMarks: MarkedDates = {};

      holidayList.forEach((holiday) => {
        const startDate = normalizeDateKey(holiday?.holidayDate);
        const endDate = normalizeDateKey(holiday?.holidayEndDate) || startDate;
        if (!startDate || !endDate) return;
        for (const date = new Date(`${startDate}T00:00:00`); date <= new Date(`${endDate}T00:00:00`); date.setDate(date.getDate() + 1)) {
          const dateKey = toLocalDateKey(date);
          holidayMap[dateKey] = holiday;
          holidayMarks[dateKey] = tile(attendanceColors.holiday, '#111827');
        }
      });

      setHolidaysByDate(holidayMap);
      setHolidayMarkedDates(holidayMarks);
    } catch (err) {
      console.error('Error fetching monthly holidays:', err);
      setHolidaysByDate({});
      setHolidayMarkedDates({});
    }
  };

  const fetchUpcomingHolidays = async () => {
    if (!Number.isFinite(employeeId) || employeeId <= 0) return;
    try {
      const res = await axios.get(
        buildApiUrl(`/api/employee/holidays/upcoming/${employeeId}`),
        { timeout: 10000, params: withClientId({}, clientId) }
      );
      const holidays: HolidayData[] = Array.isArray(res.data) ? res.data : [];
      setUpcomingHolidays(holidays);
      const seen = (await AsyncStorage.getItem(holidaySeenKey).catch(() => null) || '').split(',');
      setUnseenHoliday(holidays.some(({ id }) => !seen.includes(String(id))));
    } catch (err) {
      console.error('Error fetching upcoming holidays:', err);
      setUpcomingHolidays([]);
    }
  };

  const onDayPress = async (day: DateData) => {
    console.log('Day pressed:', day.dateString); // Debug log
    
    if (!isEmployeeReady) {
      Alert.alert('Please wait', 'Employee data is still loading...');
      return;
    }
    
    setSelectedDate(day.dateString);
    setSelectedHoliday(holidaysByDate[day.dateString] || null);
    setLoading(true);
    
    try {
      const res = await axios.get(
        buildApiUrl(`/api/attendance/${employeeId}/${day.dateString}`), 
        {
          timeout: 10000,
          headers: {
            'Content-Type': 'application/json',
          },
          params: withClientId({}, clientId),
        }
      );
      
      console.log('Daily attendance response:', res.data); // Debug log
      
      if (res.data && Object.keys(res.data).length > 0) {
        setAttendanceData(res.data);
      } else {
        setAttendanceData(null);
      }
    } catch (err: any) {
      console.error('Error fetching daily attendance:', err);
      
      if (err.response?.status === 404) {
        setAttendanceData(null);
      } else {
        Alert.alert(
          'Error',
          err.response?.data?.message || 'Failed to load daily attendance'
        );
        setAttendanceData(null);
      }
    } finally {
      setLoading(false);
      setModalVisible(true);
    }
  };

  const onMonthChange = (month: { month: number; year: number }) => {
    if (isEmployeeReady) {
      fetchMonthlyAttendance(month.month, month.year);
      fetchMonthlyHolidays(month.month, month.year);
    }
  };

  const formatDate = (dateString: string) => {
    try {
      let date: Date;
      
      if (dateString.includes('/')) {
        const [dd, mm, yyyy] = dateString.split('/');
        date = new Date(Number.parseInt(yyyy), Number.parseInt(mm) - 1, Number.parseInt(dd));
      } else if (dateString.includes('-')) {
        date = new Date(dateString);
      } else {
        date = new Date(dateString);
      }
      
      if (Number.isNaN(date.getTime())) {
        return 'Invalid Date';
      }
      
      return date.toLocaleDateString('en-US', {
        weekday: 'long',
        year: 'numeric',
        month: 'long',
        day: 'numeric',
      });
    } catch (error) {
      console.error('Error formatting date:', dateString, error);
      return 'Invalid Date';
    }
  };

  const formatTime = (timeString?: string) => {
    if (!timeString) return '--:--';
    
    try {
      const date = new Date(timeString);
      if (Number.isNaN(date.getTime())) {
        const regex = /(\d{1,2}):(\d{2})/;
        const match = regex.exec(timeString);
        if (match) {
          const hours = Number.parseInt(match[1]);
          const minutes = Number.parseInt(match[2]);
          const ampm = hours >= 12 ? 'PM' : 'AM';
          const displayHours = hours % 12 || 12;
          return `${displayHours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')} ${ampm}`;
        }
        return timeString;
      }
      
      return date.toLocaleTimeString('en-US', {
        hour: '2-digit',
        minute: '2-digit',
        hour12: true
      });
    } catch {
      return timeString || '--:--';
    }
  };

  const getStatusColor = (status?: string) => {
    if (!status) return '#757575';
    
    switch (status) {
      case 'Present': return '#4CAF50';
      case 'Absent': return '#F44336';
      case 'Late': return '#FF9800';
      case 'Half Day': return '#FFC107';
      default: return '#757575';
    }
  };

  const getHolidayTypeLabel = (holidayType?: string) => {
    if (!holidayType) return 'Holiday';
    return holidayType.toUpperCase() === 'HALF' ? 'Half Day Holiday' : 'Full Day Holiday';
  };

  const formatHolidayRange = (holiday: HolidayData) => {
    const start = formatDate(holiday.holidayDate);
    const endDate = holiday.holidayEndDate || holiday.holidayDate;
    return endDate === holiday.holidayDate ? start : `${start} to ${formatDate(endDate)}`;
  };

  const getHolidayDuration = (holiday: HolidayData) => {
    const startKey = normalizeDateKey(holiday.holidayDate);
    const endKey = normalizeDateKey(holiday.holidayEndDate) || startKey;
    if (!startKey || !endKey) return '1 day';

    const [startYear, startMonth, startDay] = startKey.split('-').map(Number);
    const [endYear, endMonth, endDay] = endKey.split('-').map(Number);
    const duration = Math.floor(
      (Date.UTC(endYear, endMonth - 1, endDay) - Date.UTC(startYear, startMonth - 1, startDay)) / 86400000
    ) + 1;
    return `${Math.max(1, duration)} ${duration === 1 ? 'day' : 'days'}`;
  };

  const getHolidayDateTile = (holiday: HolidayData) => {
    const dateKey = normalizeDateKey(holiday.holidayDate);
    if (!dateKey) return { day: '--', month: '' };
    const [year, month, day] = dateKey.split('-').map(Number);
    const localDate = new Date(year, month - 1, day);
    return {
      day: String(day),
      month: localDate.toLocaleDateString('en-US', { month: 'short' }).toUpperCase(),
    };
  };

  // Show loading while employee data is loading
  if (!isEmployeeReady) {
    return (
      <View style={[styles.loadingScreen, { backgroundColor: colors.background }]}>
        <ActivityIndicator size="large" color={colors.primary} />
        <Text style={[styles.loadingText, { color: colors.mutedText }]}>Loading employee data...</Text>
      </View>
    );
  }

  const renderModalContent = () => {
    if (loading) {
      return (
        <View style={styles.loadingContainer}>
          <ActivityIndicator size="large" color={colors.primary} />
          <Text style={[styles.loadingText, { color: colors.mutedText }]}>Loading attendance data...</Text>
        </View>
      );
    }
    
    if (attendanceData) {
      return (
        <>
          <View style={styles.dateHeader}>
            <Feather name="calendar" size={20} color={colors.primary} />
            <Text style={[styles.dateText, { color: colors.text }]}>
              {formatDate(attendanceData.date)}
            </Text>
          </View>

          <View style={[
            styles.statusCard,
            {backgroundColor: getStatusColor(attendanceData.attendanceStatus) + '20'}
          ]}>
            <Text style={[
              styles.statusText,
              {color: getStatusColor(attendanceData.attendanceStatus)}
            ]}>
              {attendanceData.attendanceStatus || 'No Status'}
            </Text>
            {!!attendanceData.dayStatus && (
              <Text style={styles.dayStatusText}>• {attendanceData.dayStatus}</Text>
            )}
          </View>

          <View style={[styles.detailsCard, { backgroundColor: colors.surface, borderColor: colors.border }]}>
            {!!selectedHoliday && (
              <View style={styles.detailRow}>
                <View style={styles.detailIcon}>
                  <Feather name="gift" size={18} color="#1976D2" />
                </View>
                <View style={styles.detailContent}>
                  <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Holiday</Text>
                  <Text style={[styles.detailValue, { color: '#1976D2' }]}>
                    {selectedHoliday.holidayName} ({getHolidayTypeLabel(selectedHoliday.holidayType)})
                  </Text>
                </View>
              </View>
            )}

            <View style={styles.detailRow}>
              <View style={styles.detailIcon}>
                <Feather name="clock" size={18} color={colors.mutedText} />
              </View>
              <View style={styles.detailContent}>
                <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Time In</Text>
                <Text style={[styles.detailValue, { color: colors.text }]}>
                  {formatTime(attendanceData.timeIn)}
                </Text>
              </View>
            </View>
            
            <View style={styles.detailRow}>
              <View style={styles.detailIcon}>
                <Feather name="clock" size={18} color={colors.mutedText} />
              </View>
              <View style={styles.detailContent}>
                <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Time Out</Text>
                <Text style={[styles.detailValue, { color: colors.text }]}>
                  {formatTime(attendanceData.timeOut)}
                </Text>
              </View>
            </View>
            
            {!!attendanceData.location && (
              <View style={styles.detailRow}>
                <View style={styles.detailIcon}>
                  <Feather name="map-pin" size={18} color={colors.mutedText} />
                </View>
                <View style={styles.detailContent}>
                  <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Location</Text>
                  <Text style={[styles.detailValue, { color: colors.text }]}>{attendanceData.location}</Text>
                </View>
              </View>
            )}
            
            {attendanceData.missedTimes != null && attendanceData.missedTimes > 0 && (
              <View style={styles.detailRow}>
                <View style={styles.detailIcon}>
                  <Feather name="alert-circle" size={18} color="#F44336" />
                </View>
                <View style={styles.detailContent}>
                  <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Missed Time</Text>
                  <Text style={[styles.detailValue, {color: '#F44336'}]}>
                    {attendanceData.missedTimes} minutes
                  </Text>
                </View>
              </View>
            )}
            
            {!!attendanceData.timoutReason && (
              <View style={styles.detailRow}>
                <View style={styles.detailIcon}>
                  <Feather name="info" size={18} color="#FF9800" />
                </View>
                <View style={styles.detailContent}>
                  <Text style={[styles.detailLabel, { color: colors.mutedText }]}>Reason</Text>
                  <Text style={[styles.detailValue, {color: '#FF9800'}]}>
                    {attendanceData.timoutReason}
                  </Text>
                </View>
              </View>
            )}
          </View>

          {(!!attendanceData.imageInBase64 || !!attendanceData.imageOutBase64) && (
            <View style={styles.imagesSection}>
              <Text style={styles.sectionTitle}>Check-in Photos</Text>
              <View style={styles.imageRow}>
                {attendanceData.imageInBase64 ? (
                  <View style={styles.imageContainer}>
                    <Image 
                      source={{ 
                        uri: `data:image/jpeg;base64,${attendanceData.imageInBase64}`,
                        cache: 'force-cache'
                      }} 
                      style={styles.image}
                      resizeMode="cover"
                      onError={(e) => console.log('Image load error:', e.nativeEvent.error)}
                    />
                    <Text style={styles.imageLabel}>Check-in</Text>
                  </View>
                ) : (
                  <View style={styles.noImageContainer}>
                    <Feather name="camera-off" size={32} color="#9CA3AF" />
                    <Text style={styles.noImageText}>No check-in photo</Text>
                  </View>
                )}
                
                {attendanceData.imageOutBase64 ? (
                  <View style={styles.imageContainer}>
                    <Image 
                      source={{ 
                        uri: `data:image/jpeg;base64,${attendanceData.imageOutBase64}`,
                        cache: 'force-cache'
                      }} 
                      style={styles.image}
                      resizeMode="cover"
                      onError={(e) => console.log('Image load error:', e.nativeEvent.error)}
                    />
                    <Text style={styles.imageLabel}>Check-out</Text>
                  </View>
                ) : (
                  <View style={styles.noImageContainer}>
                    <Feather name="camera-off" size={32} color="#9CA3AF" />
                    <Text style={styles.noImageText}>No check-out photo</Text>
                  </View>
                )}
              </View>
            </View>
          )}
        </>
      );
    }

    if (selectedHoliday) {
      return (
        <View style={styles.noDataContainer}>
          <Feather name="gift" size={48} color="#1976D2" />
          <Text style={[styles.noDataText, { color: '#1976D2' }]}>{selectedHoliday.holidayName}</Text>
          <Text style={styles.noDataSubtext}>{getHolidayTypeLabel(selectedHoliday.holidayType)}</Text>
          <Text style={styles.noDataSubtext}>
            {selectedDate ? formatDate(selectedDate) : selectedHoliday.holidayDate}
          </Text>
        </View>
      );
    }
    
    return (
      <View style={styles.noDataContainer}>
        <Feather name="calendar" size={48} color="#9CA3AF" />
        <Text style={styles.noDataText}>No attendance record found for this date</Text>
        <Text style={styles.noDataSubtext}>
          {selectedDate ? formatDate(selectedDate) : 'Selected date'}
        </Text>
      </View>
    );
  };

  const getStatusBarPadding = () => {
    const iosPadding = 60;
    const androidPadding = StatusBar.currentHeight ? StatusBar.currentHeight + 10 : 40;
    return Platform.OS === 'ios' ? iosPadding : androidPadding;
  };

  const modalContainerStyle = {
    flex: 1,
    backgroundColor: colors.background,
    paddingTop: getStatusBarPadding(),
  };

  return (
    <View style={[styles.container, { backgroundColor: colors.background }]}>
      <StatusBar backgroundColor="#7726B9" barStyle="light-content" />
      <LinearGradient
        colors={['#7726B9', '#5E1D9E']}
        style={styles.header}
        start={{ x: 0, y: 0 }}
        end={{ x: 1, y: 0 }}
      >
        <Text style={styles.headerTitle}>Calendar</Text>
      </LinearGradient>

      <View style={[styles.segmentedControl, { backgroundColor: colors.surface, borderColor: colors.border }]}>
        <TouchableOpacity
          onPress={() => {
            setActiveTab('holidays');
            setUnseenHoliday(false);
            void AsyncStorage.setItem(holidaySeenKey, upcomingHolidays.map(({ id }) => id).join(',')).catch(() => {});
          }}
          style={[styles.segmentButton, activeTab === 'holidays' && { backgroundColor: colors.primary }]}
        >
          <Text style={[styles.segmentText, { color: activeTab === 'holidays' ? '#ffffff' : colors.mutedText }]}>Upcoming Holidays</Text>
          {unseenHoliday && activeTab !== 'holidays' && (
            <View accessible accessibilityLabel="New holiday"
              style={{ position: 'absolute', top: 5, right: 6, width: 8, height: 8, borderRadius: 4, backgroundColor: '#22c55e' }} />
          )}
        </TouchableOpacity>
        <TouchableOpacity
          onPress={() => setActiveTab('attendance')}
          style={[styles.segmentButton, activeTab === 'attendance' && { backgroundColor: colors.primary }]}
        >
          <Text style={[styles.segmentText, { color: activeTab === 'attendance' ? '#ffffff' : colors.mutedText }]}>Attendance</Text>
        </TouchableOpacity>
      </View>

      {activeTab === 'holidays' ? (
        <ScrollView style={styles.holidayList} contentContainerStyle={styles.holidayListContent} showsVerticalScrollIndicator={false}>
          {upcomingHolidays.length === 0 ? (
            <View style={[styles.emptyHolidayState, { backgroundColor: colors.surface, borderColor: colors.border }]}>
              <Feather name="calendar" size={36} color={colors.mutedText} />
              <Text style={[styles.emptyHolidayText, { color: colors.mutedText }]}>No upcoming holidays announced.</Text>
            </View>
          ) : upcomingHolidays.map((holiday) => {
            const isHalfDay = holiday.holidayType === 'HALF';
            const tile = getHolidayDateTile(holiday);
            const accentColor = isHalfDay ? '#7c3aed' : '#2563eb';
            return (
              <View key={String(holiday.id)} style={[styles.holidayCard, { backgroundColor: colors.surface, borderColor: colors.border }]}>
                <View style={[styles.holidayAccent, { backgroundColor: accentColor }]} />
                <View style={[styles.holidayDateTile, { backgroundColor: isHalfDay ? '#f3e8ff' : '#e0f2fe' }]}>
                  <Text style={[styles.holidayTileDay, { color: accentColor }]}>{tile.day}</Text>
                  <Text style={[styles.holidayTileMonth, { color: accentColor }]}>{tile.month}</Text>
                </View>
                <View style={styles.holidayDetails}>
                  <View style={styles.holidayTitleRow}>
                    <Text numberOfLines={1} style={[styles.holidayName, { color: colors.text }]}>{holiday.holidayName || 'Holiday'}</Text>
                    <View style={[styles.durationBadge, { backgroundColor: isHalfDay ? '#f3e8ff' : '#e0f2fe' }]}>
                      <Feather name="clock" size={12} color={accentColor} />
                      <Text style={[styles.durationText, { color: accentColor }]}>{getHolidayDuration(holiday)}</Text>
                    </View>
                  </View>
                  <View style={styles.holidayMetaRow}>
                    <Feather name="calendar" size={14} color={colors.mutedText} />
                    <Text numberOfLines={2} style={[styles.holidayDate, { color: colors.mutedText }]}>{formatHolidayRange(holiday)}</Text>
                  </View>
                  <View style={styles.holidayMetaRow}>
                    <Feather name={isHalfDay ? 'sun' : 'gift'} size={14} color={accentColor} />
                    <Text style={[styles.holidayType, { color: colors.mutedText }]}>{getHolidayTypeLabel(holiday.holidayType)}</Text>
                  </View>
                </View>
              </View>
            );
          })}
        </ScrollView>
      ) : (
      <ScrollView contentContainerStyle={[styles.calendarWrapper, { paddingBottom: 72 + Math.max(bottom, 8) }]}>
        {isLoadingMonthly && (
          <View style={styles.monthlyLoading}>
            <ActivityIndicator size="small" color={colors.primary} />
          </View>
        )}
        
        <View style={[styles.calendarContainer, { backgroundColor: colors.surface, borderColor: colors.border }]}>
          <Calendar
            markingType="custom"
            markedDates={{
              ...markedDates,
              ...(selectedDate && {
                [selectedDate]: {
                  ...markedDates[selectedDate],
                  selected: true,
                  selectedColor: '#007AFF',
                }
              })
            }}
            onDayPress={onDayPress}
            onMonthChange={onMonthChange}
            theme={{
              backgroundColor: colors.surface,
              calendarBackground: colors.surface,
              textSectionTitleColor: colors.mutedText,
              selectedDayBackgroundColor: colors.primary,
              selectedDayTextColor: '#FFFFFF',
              todayTextColor: colors.primary,
              dayTextColor: colors.text,
              textDisabledColor: isDark ? '#475569' : '#D1D5DB',
              dotColor: colors.primary,
              selectedDotColor: '#FFFFFF',
              arrowColor: colors.primary,
              disabledArrowColor: isDark ? '#475569' : '#D1D5DB',
              monthTextColor: colors.text,
              indicatorColor: colors.primary,
              textDayFontSize: 14,
              textMonthFontSize: 16,
              textDayHeaderFontSize: 12,
            }}
            style={styles.calendar}
            enableSwipeMonths={true}
          />
        </View>
          <View style={{ marginTop: 'auto', paddingTop: 12, width: '100%', maxWidth: 400,
            flexDirection: 'row', flexWrap: 'wrap', rowGap: 10 }}>
            {[
              ['Present', attendanceColors.present], ['Absent', attendanceColors.absent],
              ['Week Off', attendanceColors.weekOff], ['Holiday', attendanceColors.holiday],
              ['Missed Clock-out', attendanceColors.missing], ['Approved CL', attendanceColors.approvedCL],
            ].map(([label, backgroundColor]) => (
              <View key={label} style={{ width: '50%', paddingRight: 6, flexDirection: 'row', alignItems: 'center', gap: 7 }}>
                <View style={{ width: 16, height: 16, borderRadius: 4, backgroundColor,
                  borderWidth: 1, borderColor: '#94a3b8' }} />
                <Text style={{ color: colors.text, fontSize: 15, fontWeight: '600', flexShrink: 1 }}>{label}</Text>
              </View>
            ))}
          </View>
      </ScrollView>
      )}

      <Modal 
        visible={modalVisible} 
        animationType="slide" 
        onRequestClose={() => setModalVisible(false)}
        presentationStyle="pageSheet"
        statusBarTranslucent={false}
      >
        <View style={modalContainerStyle}>
          <View style={[styles.modalHeader, { borderBottomColor: colors.border }]}>
            <Text style={[styles.modalTitle, { color: colors.text }]}>Attendance / Holiday Details</Text>
            <TouchableOpacity 
              style={styles.closeButton}
              onPress={() => setModalVisible(false)}
              activeOpacity={0.7}
            >
              <Feather name="x" size={24} color="#6B7280" />
            </TouchableOpacity>
          </View>

          <ScrollView 
            style={styles.modalContent} 
            showsVerticalScrollIndicator={false}
            contentContainerStyle={{ paddingBottom: 20 }}
          >
            {renderModalContent()}
          </ScrollView>
        </View>
      </Modal>
      
      <BottomNavBar activeTab="" />
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#F9FAFB',
  },
  loadingScreen: {
    flex: 1,
    justifyContent: 'center',
    alignItems: 'center',
    backgroundColor: '#F9FAFB',
  },
  header: {
    paddingTop: Platform.OS === 'ios' ? 50 : 30,
    paddingBottom: 20,
    paddingHorizontal: 20,
    borderBottomLeftRadius: 20,
    borderBottomRightRadius: 20,
    marginBottom: 16,
  },
  headerTitle: {
    fontSize: 24,
    fontWeight: 'bold',
    color: '#ffffff',
    marginBottom: 4,
  },
  segmentedControl: {
    flexDirection: 'row',
    marginHorizontal: 16,
    marginBottom: 4,
    padding: 4,
    borderWidth: 1,
    borderRadius: 8,
  },
  segmentButton: {
    flex: 1,
    minHeight: 40,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 6,
  },
  segmentText: {
    fontSize: 13,
    fontWeight: '700',
  },
  holidayList: {
    flex: 1,
  },
  holidayListContent: {
    padding: 16,
    paddingBottom: 32,
  },
  holidayCard: {
    flexDirection: 'row',
    borderWidth: 1,
    borderRadius: 8,
    minHeight: 112,
    marginBottom: 10,
    overflow: 'hidden',
  },
  holidayAccent: {
    width: 4,
  },
  holidayDateTile: {
    width: 58,
    margin: 12,
    marginRight: 2,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  holidayTileDay: {
    fontSize: 24,
    fontWeight: '800',
    lineHeight: 28,
  },
  holidayTileMonth: {
    fontSize: 11,
    fontWeight: '800',
    marginTop: 2,
  },
  holidayDetails: {
    flex: 1,
    paddingVertical: 13,
    paddingRight: 12,
  },
  holidayTitleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  holidayName: {
    fontSize: 16,
    fontWeight: '700',
    flex: 1,
  },
  durationBadge: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    paddingHorizontal: 7,
    paddingVertical: 4,
    borderRadius: 6,
  },
  durationText: {
    fontSize: 11,
    fontWeight: '800',
  },
  holidayDate: {
    fontSize: 13,
    lineHeight: 18,
    flex: 1,
  },
  holidayType: {
    fontSize: 12,
  },
  holidayMetaRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 7,
    marginTop: 7,
  },
  emptyHolidayState: {
    alignItems: 'center',
    borderWidth: 1,
    borderRadius: 8,
    padding: 28,
    marginTop: 20,
  },
  emptyHolidayText: {
    marginTop: 10,
    fontSize: 14,
  },
  calendarWrapper: {
    flexGrow: 1,
    alignItems: 'center',
    padding: 16,
  },
  monthlyLoading: {
    position: 'absolute',
    top: 0,
    right: 20,
    zIndex: 10,
  },
  calendarContainer: {
    width: '100%',
    maxWidth: 400,
    backgroundColor: '#FFFFFF',
    borderRadius: 16,
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.05,
    shadowRadius: 8,
    elevation: 2,
    padding: 12,
  },
  calendar: {
    borderRadius: 12,
  },
  dayContainer: {
    width: 36,
    height: 36,
    justifyContent: 'center',
    alignItems: 'center',
    borderRadius: 8,
    margin: 2,
  },
  dayText: {
    fontSize: 14,
    color: '#1F2937',
    fontWeight: '500',
  },
  disabledText: {
    color: '#D1D5DB',
  },
  todayContainer: {
    borderWidth: 1,
    borderColor: '#007AFF',
  },
  todayText: {
    color: '#007AFF',
  },
  selectedDayContainer: {
    backgroundColor: '#007AFF',
  },
  selectedDayText: {
    color: '#FFFFFF',
    fontWeight: '600',
  },
  dot: {
    position: 'absolute',
    bottom: 2,
    width: 6,
    height: 6,
    borderRadius: 3,
  },
  modalHeader: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    padding: 20,
    borderBottomWidth: 1,
    borderBottomColor: '#E5E7EB',
  },
  modalTitle: {
    fontSize: 20,
    fontWeight: '600',
    color: '#111827',
  },
  closeButton: {
    padding: 8,
    borderRadius: 12,
  },
  modalContent: {
    flex: 1,
  },
  dateHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 16,
    padding: 16,
    backgroundColor: '#F3F4F6',
    borderRadius: 12,
    marginHorizontal: 20,
    marginTop: 10,
  },
  dateText: {
    fontSize: 16,
    fontWeight: '600',
    color: '#111827',
    marginLeft: 8,
    flex: 1,
  },
  statusCard: {
    flexDirection: 'row',
    alignItems: 'center',
    padding: 12,
    borderRadius: 8,
    marginBottom: 16,
    alignSelf: 'flex-start',
    marginHorizontal: 20,
  },
  statusText: {
    fontSize: 14,
    fontWeight: '600',
  },
  dayStatusText: {
    fontSize: 14,
    color: '#6B7280',
    marginLeft: 8,
  },
  detailsCard: {
    backgroundColor: '#F9FAFB',
    borderRadius: 12,
    padding: 16,
    marginBottom: 24,
    marginHorizontal: 20,
  },
  detailRow: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 16,
  },
  detailIcon: {
    width: 36,
    height: 36,
    borderRadius: 8,
    backgroundColor: '#E5E7EB',
    justifyContent: 'center',
    alignItems: 'center',
    marginRight: 12,
  },
  detailContent: {
    flex: 1,
  },
  detailLabel: {
    fontSize: 13,
    color: '#6B7280',
    marginBottom: 2,
  },
  detailValue: {
    fontSize: 15,
    fontWeight: '600',
    color: '#111827',
  },
  imagesSection: {
    marginBottom: 24,
    marginHorizontal: 20,
  },
  sectionTitle: {
    fontSize: 16,
    fontWeight: '600',
    color: '#111827',
    marginBottom: 12,
  },
  imageRow: {
    flexDirection: 'row',
    gap: 12,
  },
  imageContainer: {
    flex: 1,
    borderRadius: 12,
    overflow: 'hidden',
    backgroundColor: '#F3F4F6',
  },
  image: {
    width: '100%',
    height: 150,
    backgroundColor: '#F3F4F6',
  },
  imageLabel: {
    textAlign: 'center',
    paddingVertical: 8,
    fontSize: 12,
    color: '#6B7280',
    backgroundColor: '#F3F4F6',
  },
  noImageContainer: {
    flex: 1,
    height: 150,
    justifyContent: 'center',
    alignItems: 'center',
    borderRadius: 12,
    backgroundColor: '#F3F4F6',
  },
  noImageText: {
    fontSize: 12,
    color: '#9CA3AF',
    marginTop: 8,
  },
  loadingContainer: {
    paddingVertical: 60,
    alignItems: 'center',
  },
  loadingText: {
    fontSize: 14,
    color: '#6B7280',
    marginTop: 16,
  },
  noDataContainer: {
    paddingVertical: 60,
    alignItems: 'center',
    marginHorizontal: 20,
  },
  noDataText: {
    fontSize: 16,
    color: '#6B7280',
    textAlign: 'center',
    marginTop: 16,
    marginBottom: 8,
  },
  noDataSubtext: {
    fontSize: 14,
    color: '#9CA3AF',
    textAlign: 'center',
  },
});

