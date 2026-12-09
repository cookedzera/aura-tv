package app.aura.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * The screensaver's quotes, chosen by hand and kept in the app: lines from literature, philosophy,
 * poetry and science, each checked against its source and signed with who wrote it and where, in
 * public-domain texts and translations. Short enough to sit low on the left as a gallery caption.
 * Nothing here is fetched, so the quotes are the same offline as on.
 */
final class Quotes {
    private Quotes() {
    }

    /** How many of the latest never come straight back when every quote has been shown and the round begins again. */
    static final int RECENT = 24;

    /** {words, author, work}; the work is empty where the words have no one source to name. */
    static final String[][] ALL = {
            // Shakespeare
            {"We are such stuff as dreams are made on, and our little life is rounded with a sleep.", "William Shakespeare", "The Tempest"},
            {"What’s past is prologue.", "William Shakespeare", "The Tempest"},
            {"There is nothing either good or bad, but thinking makes it so.", "William Shakespeare", "Hamlet"},
            {"The fault, dear Brutus, is not in our stars, but in ourselves.", "William Shakespeare", "Julius Caesar"},
            {"Love all, trust a few, do wrong to none.", "William Shakespeare", "All’s Well That Ends Well"},
            {"How far that little candle throws his beams! So shines a good deed in a naughty world.", "William Shakespeare", "The Merchant of Venice"},
            {"Our doubts are traitors, and make us lose the good we oft might win by fearing to attempt.", "William Shakespeare", "Measure for Measure"},
            {"The robbed that smiles steals something from the thief.", "William Shakespeare", "Othello"},
            {"One touch of nature makes the whole world kin.", "William Shakespeare", "Troilus and Cressida"},
            {"Things won are done; joy’s soul lies in the doing.", "William Shakespeare", "Troilus and Cressida"},
            {"Sweet are the uses of adversity.", "William Shakespeare", "As You Like It"},
            {"All the world’s a stage, and all the men and women merely players.", "William Shakespeare", "As You Like It"},
            {"The course of true love never did run smooth.", "William Shakespeare", "A Midsummer Night’s Dream"},
            {"I wasted time, and now doth time waste me.", "William Shakespeare", "Richard II"},

            // the ancients
            {"The unexamined life is not worth living.", "Socrates", "Plato, Apology"},
            {"Wonder is the feeling of a philosopher, and philosophy begins in wonder.", "Plato", "Theaetetus"},
            {"One swallow does not make a summer, nor does one day.", "Aristotle", "Nicomachean Ethics"},
            {"No man ever steps in the same river twice.", "Heraclitus", ""},
            {"The sun is new each day.", "Heraclitus", ""},
            {"A man’s character is his fate.", "Heraclitus", ""},
            {"Do not spoil what you have by desiring what you have not.", "Epicurus", ""},
            {"A journey of a thousand miles begins with a single step.", "Lao Tzu", "Tao Te Ching"},
            {"Knowing others is wisdom; knowing yourself is enlightenment.", "Lao Tzu", "Tao Te Ching"},
            {"What you do not want done to yourself, do not do to others.", "Confucius", "Analects"},
            {"When you know a thing, to hold that you know it; and when you do not know a thing, to allow that you do not know it: this is knowledge.", "Confucius", "Analects"},
            {"Fortune favours the bold.", "Virgil", "Aeneid"},
            {"Seize the day, and put as little trust as you can in tomorrow.", "Horace", "Odes"},
            {"Be patient and tough; some day this pain will be useful to you.", "Ovid", "Amores"},
            {"If you have a garden in your library, nothing will be wanting.", "Cicero", "Letters to Friends"},
            {"Gratitude is not only the greatest of virtues, but the parent of all the others.", "Cicero", "Pro Plancio"},
            {"We are more often frightened than hurt; and we suffer more from imagination than from reality.", "Seneca", "Letters to Lucilius"},
            {"It is not that we have a short space of time, but that we waste much of it.", "Seneca", "On the Shortness of Life"},
            {"While we are postponing, life speeds by.", "Seneca", "Letters to Lucilius"},
            {"As it is with a play, so it is with life: what matters is not how long the acting lasts, but how good it is.", "Seneca", "Letters to Lucilius"},
            {"Begin at once to live, and count each separate day as a separate life.", "Seneca", "Letters to Lucilius"},
            {"Wherever there is a human being, there is an opportunity for a kindness.", "Seneca", "On the Happy Life"},
            {"Men are disturbed not by the things which happen, but by the opinions about the things.", "Epictetus", "Enchiridion"},
            {"First say to yourself what you would be; and then do what you have to do.", "Epictetus", "Discourses"},
            {"No man is free who is not master of himself.", "Epictetus", "Fragments"},
            {"Very little is needed to make a happy life.", "Marcus Aurelius", "Meditations"},
            {"No longer talk at all about the kind of man that a good man ought to be, but be such.", "Marcus Aurelius", "Meditations"},
            {"Such as are thy habitual thoughts, such also will be the character of thy mind; for the soul is dyed by the thoughts.", "Marcus Aurelius", "Meditations"},
            {"Everything is only for a day, both that which remembers and that which is remembered.", "Marcus Aurelius", "Meditations"},
            {"Look within. Within is the fountain of good, and it will ever bubble up, if thou wilt ever dig.", "Marcus Aurelius", "Meditations"},
            {"The art of life is more like the wrestler’s art than the dancer’s.", "Marcus Aurelius", "Meditations"},
            {"To every thing there is a season, and a time to every purpose under the heaven.", "Ecclesiastes", "King James Bible"},
            {"The Love which moves the sun and the other stars.", "Dante Alighieri", "Paradiso"},

            // the philosophers and essayists
            {"Every man bears the whole form of the human condition.", "Michel de Montaigne", "Essays"},
            {"When I play with my cat, who knows whether she is not amusing herself with me more than I with her?", "Michel de Montaigne", "Essays"},
            {"Some books are to be tasted, others to be swallowed, and some few to be chewed and digested.", "Francis Bacon", "Of Studies"},
            {"A wise man will make more opportunities than he finds.", "Francis Bacon", "Of Ceremonies and Respects"},
            {"The heart has its reasons, which reason does not know.", "Blaise Pascal", "Pensées"},
            {"All the unhappiness of men arises from one single fact, that they cannot stay quietly in their own chamber.", "Blaise Pascal", "Pensées"},
            {"I have made this letter longer than usual, only because I have not had the time to make it shorter.", "Blaise Pascal", "Provincial Letters"},
            {"All things excellent are as difficult as they are rare.", "Baruch Spinoza", "Ethics"},
            {"We must cultivate our garden.", "Voltaire", "Candide"},
            {"The best is the enemy of the good.", "Voltaire", ""},
            {"Beauty is no quality in things themselves: it exists merely in the mind which contemplates them.", "David Hume", "Of the Standard of Taste"},
            {"Two things fill the mind with ever new and increasing admiration and awe: the starry heavens above me and the moral law within me.", "Immanuel Kant", "Critique of Practical Reason"},
            {"What we hope ever to do with ease, we must learn first to do with diligence.", "Samuel Johnson", ""},
            {"The true art of memory is the art of attention.", "Samuel Johnson", "The Idler"},
            {"Well done is better than well said.", "Benjamin Franklin", "Poor Richard’s Almanack"},
            {"Lost time is never found again.", "Benjamin Franklin", "Poor Richard’s Almanack"},
            {"Life can only be understood backwards; but it must be lived forwards.", "Søren Kierkegaard", "Journals"},
            {"He who has a why to live can bear almost any how.", "Friedrich Nietzsche", "Twilight of the Idols"},
            {"Without music, life would be a mistake.", "Friedrich Nietzsche", "Twilight of the Idols"},
            {"One must still have chaos in oneself to be able to give birth to a dancing star.", "Friedrich Nietzsche", "Thus Spoke Zarathustra"},
            {"There is no wealth but life.", "John Ruskin", "Unto This Last"},
            {"Have nothing in your houses that you do not know to be useful, or believe to be beautiful.", "William Morris", "The Beauty of Life"},

            // the poets
            {"The mind is its own place, and in itself can make a Heav’n of Hell, a Hell of Heav’n.", "John Milton", "Paradise Lost"},
            {"They also serve who only stand and wait.", "John Milton", "Sonnet XIX"},
            {"No man is an island, entire of itself.", "John Donne", "Devotions upon Emergent Occasions"},
            {"To err is human, to forgive divine.", "Alexander Pope", "An Essay on Criticism"},
            {"Hope springs eternal in the human breast.", "Alexander Pope", "An Essay on Man"},
            {"To see a World in a Grain of Sand, and a Heaven in a Wild Flower, hold Infinity in the palm of your hand, and Eternity in an hour.", "William Blake", "Auguries of Innocence"},
            {"The tree which moves some to tears of joy is in the eyes of others only a green thing that stands in the way.", "William Blake", "Letter to Dr Trusler"},
            {"Energy is Eternal Delight.", "William Blake", "The Marriage of Heaven and Hell"},
            {"The best-laid schemes o’ mice an’ men gang aft agley.", "Robert Burns", "To a Mouse"},
            {"Come forth into the light of things, let Nature be your teacher.", "William Wordsworth", "The Tables Turned"},
            {"The Child is father of the Man.", "William Wordsworth", "My Heart Leaps Up"},
            {"The world is too much with us; late and soon, getting and spending, we lay waste our powers.", "William Wordsworth", "The World Is Too Much with Us"},
            {"There is a pleasure in the pathless woods, there is a rapture on the lonely shore.", "Lord Byron", "Childe Harold’s Pilgrimage"},
            {"If Winter comes, can Spring be far behind?", "Percy Bysshe Shelley", "Ode to the West Wind"},
            {"A thing of beauty is a joy for ever.", "John Keats", "Endymion"},
            {"Beauty is truth, truth beauty, that is all ye know on earth, and all ye need to know.", "John Keats", "Ode on a Grecian Urn"},
            {"The poetry of earth is never dead.", "John Keats", "On the Grasshopper and Cricket"},
            {"I am certain of nothing but the holiness of the Heart’s affections and the truth of Imagination.", "John Keats", "Letter to Benjamin Bailey"},
            {"I have loved the principle of beauty in all things.", "John Keats", "Letter to Fanny Brawne"},
            {"’Tis better to have loved and lost than never to have loved at all.", "Alfred, Lord Tennyson", "In Memoriam"},
            {"To strive, to seek, to find, and not to yield.", "Alfred, Lord Tennyson", "Ulysses"},
            {"Ah, but a man’s reach should exceed his grasp, or what’s a heaven for?", "Robert Browning", "Andrea del Sarto"},
            {"Grow old along with me! The best is yet to be.", "Robert Browning", "Rabbi Ben Ezra"},
            {"Earth’s crammed with heaven, and every common bush afire with God.", "Elizabeth Barrett Browning", "Aurora Leigh"},
            {"Into each life some rain must fall.", "Henry Wadsworth Longfellow", "The Rainy Day"},
            {"Who has seen the wind? Neither I nor you: but when the leaves hang trembling, the wind is passing through.", "Christina Rossetti", "Sing-Song"},
            {"Hope is the thing with feathers that perches in the soul.", "Emily Dickinson", ""},
            {"Forever is composed of Nows.", "Emily Dickinson", ""},
            {"That it will never come again is what makes life so sweet.", "Emily Dickinson", ""},
            {"Tell all the truth but tell it slant.", "Emily Dickinson", ""},
            {"The Soul should always stand ajar.", "Emily Dickinson", ""},
            {"Not knowing when the Dawn will come, I open every Door.", "Emily Dickinson", ""},
            {"I dwell in Possibility, a fairer House than Prose.", "Emily Dickinson", ""},
            {"Do I contradict myself? Very well then I contradict myself; I am large, I contain multitudes.", "Walt Whitman", "Song of Myself"},
            {"I believe a leaf of grass is no less than the journey-work of the stars.", "Walt Whitman", "Song of Myself"},
            {"The world is charged with the grandeur of God.", "Gerard Manley Hopkins", "God’s Grandeur"},
            {"Tread softly because you tread on my dreams.", "W. B. Yeats", "He Wishes for the Cloths of Heaven"},
            {"The best way out is always through.", "Robert Frost", "A Servant to Servants"},
            {"Two roads diverged in a wood, and I took the one less traveled by, and that has made all the difference.", "Robert Frost", "The Road Not Taken"},
            {"Let life be beautiful like summer flowers and death like autumn leaves.", "Rabindranath Tagore", "Stray Birds"},
            {"Faith is the bird that feels the light and sings when the dawn is still dark.", "Rabindranath Tagore", "Fireflies"},
            {"The butterfly counts not months but moments, and has time enough.", "Rabindranath Tagore", "Fireflies"},
            {"Work is love made visible.", "Kahlil Gibran", "The Prophet"},
            {"The deeper that sorrow carves into your being, the more joy you can contain.", "Kahlil Gibran", "The Prophet"},
            {"Be patient toward all that is unsolved in your heart and try to love the questions themselves.", "Rainer Maria Rilke", "Letters to a Young Poet"},

            // Emerson, Thoreau and Muir
            {"Adopt the pace of nature: her secret is patience.", "Ralph Waldo Emerson", "Education"},
            {"Nothing great was ever achieved without enthusiasm.", "Ralph Waldo Emerson", "Circles"},
            {"The years teach much which the days never know.", "Ralph Waldo Emerson", "Experience"},
            {"Every artist was first an amateur.", "Ralph Waldo Emerson", "Progress of Culture"},
            {"A foolish consistency is the hobgoblin of little minds.", "Ralph Waldo Emerson", "Self-Reliance"},
            {"Trust thyself: every heart vibrates to that iron string.", "Ralph Waldo Emerson", "Self-Reliance"},
            {"The earth laughs in flowers.", "Ralph Waldo Emerson", "Hamatreya"},
            {"Heaven is under our feet as well as over our heads.", "Henry David Thoreau", "Walden"},
            {"I went to the woods because I wished to live deliberately, to front only the essential facts of life.", "Henry David Thoreau", "Walden"},
            {"The mass of men lead lives of quiet desperation.", "Henry David Thoreau", "Walden"},
            {"Our life is frittered away by detail. Simplify, simplify.", "Henry David Thoreau", "Walden"},
            {"Time is but the stream I go a-fishing in.", "Henry David Thoreau", "Walden"},
            {"We need the tonic of wildness.", "Henry David Thoreau", "Walden"},
            {"Rather than love, than money, than fame, give me truth.", "Henry David Thoreau", "Walden"},
            {"In every walk with nature one receives far more than he seeks.", "John Muir", "Steep Trails"},
            {"The mountains are calling and I must go.", "John Muir", "Letter to his sister"},

            // the novelists
            {"There is no charm equal to tenderness of heart.", "Jane Austen", "Emma"},
            {"We have all a better guide in ourselves, if we would attend to it, than any other person can be.", "Jane Austen", "Mansfield Park"},
            {"I declare after all there is no enjoyment like reading!", "Jane Austen", "Pride and Prejudice"},
            {"Nothing is so painful to the human mind as a great and sudden change.", "Mary Shelley", "Frankenstein"},
            {"I am no bird; and no net ensnares me: I am a free human being with an independent will.", "Charlotte Brontë", "Jane Eyre"},
            {"Whatever our souls are made of, his and mine are the same.", "Emily Brontë", "Wuthering Heights"},
            {"What do we live for, if it is not to make life less difficult to each other?", "George Eliot", "Middlemarch"},
            {"The growing good of the world is partly dependent on unhistoric acts.", "George Eliot", "Middlemarch"},
            {"It was the best of times, it was the worst of times.", "Charles Dickens", "A Tale of Two Cities"},
            {"No one is useless in this world who lightens the burden of it to any one else.", "Charles Dickens", "Our Mutual Friend"},
            {"All human wisdom is contained in these two words: Wait and Hope.", "Alexandre Dumas", "The Count of Monte Cristo"},
            {"All happy families are alike; each unhappy family is unhappy in its own way.", "Leo Tolstoy", "Anna Karenina"},
            {"The two most powerful warriors are patience and time.", "Leo Tolstoy", "War and Peace"},
            {"Beauty will save the world.", "Fyodor Dostoevsky", "The Idiot"},
            {"It is better to fail in originality than to succeed in imitation.", "Herman Melville", "Hawthorne and His Mosses"},
            {"Just living is not enough. One must have sunshine, freedom, and a little flower.", "Hans Christian Andersen", "The Butterfly"},
            {"To travel hopefully is a better thing than to arrive.", "Robert Louis Stevenson", "El Dorado"},
            {"I travel not to go anywhere, but to go. I travel for travel’s sake. The great affair is to move.", "Robert Louis Stevenson", "Travels with a Donkey"},
            {"There is no duty we so much underrate as the duty of being happy.", "Robert Louis Stevenson", "An Apology for Idlers"},
            {"Courage is resistance to fear, mastery of fear, not absence of fear.", "Mark Twain", "Pudd’nhead Wilson"},
            {"Travel is fatal to prejudice, bigotry, and narrow-mindedness.", "Mark Twain", "The Innocents Abroad"},
            {"Always do right. This will gratify some people and astonish the rest.", "Mark Twain", ""},
            {"We are all in the gutter, but some of us are looking at the stars.", "Oscar Wilde", "Lady Windermere’s Fan"},
            {"Experience is the name every one gives to their mistakes.", "Oscar Wilde", "Lady Windermere’s Fan"},
            {"To live is the rarest thing in the world. Most people exist, that is all.", "Oscar Wilde", "The Soul of Man under Socialism"},
            {"Why, sometimes I’ve believed as many as six impossible things before breakfast.", "Lewis Carroll", "Through the Looking-Glass"},
            {"It’s no use going back to yesterday, because I was a different person then.", "Lewis Carroll", "Alice’s Adventures in Wonderland"},
            {"You see, but you do not observe.", "Arthur Conan Doyle", "A Scandal in Bohemia"},
            {"To die will be an awfully big adventure.", "J. M. Barrie", "Peter Pan"},
            {"There is nothing, absolutely nothing, half so much worth doing as simply messing about in boats.", "Kenneth Grahame", "The Wind in the Willows"},
            {"Isn’t it nice to think that tomorrow is a new day with no mistakes in it yet?", "L. M. Montgomery", "Anne of Green Gables"},
            {"I’m not afraid of storms, for I’m learning how to sail my ship.", "Louisa May Alcott", "Little Women"},
            {"The world will never starve for want of wonders; but only for want of wonder.", "G. K. Chesterton", "Tremendous Trifles"},
            {"There is no such thing on earth as an uninteresting subject; the only thing that can exist is an uninterested person.", "G. K. Chesterton", "Heretics"},
            {"Only connect the prose and the passion, and both will be exalted.", "E. M. Forster", "Howards End"},
            {"One cannot think well, love well, sleep well, if one has not dined well.", "Virginia Woolf", "A Room of One’s Own"},
            {"So we beat on, boats against the current, borne back ceaselessly into the past.", "F. Scott Fitzgerald", "The Great Gatsby"},

            // the painters and scientists
            {"Iron rusts from disuse; stagnant water loses its purity and in cold weather becomes frozen; even so does inaction sap the vigour of the mind.", "Leonardo da Vinci", "Notebooks"},
            {"I often think that the night is more alive and more richly coloured than the day.", "Vincent van Gogh", "Letter to Theo"},
            {"What would life be if we had no courage to attempt anything?", "Vincent van Gogh", "Letter to Theo"},
            {"Do nothing which is of no use.", "Miyamoto Musashi", "The Book of Five Rings"},
            {"Philosophy is written in this grand book, the universe, which stands continually open to our gaze.", "Galileo Galilei", "The Assayer"},
            {"If I have seen further it is by standing on the shoulders of Giants.", "Isaac Newton", "Letter to Robert Hooke"},
            {"Nothing is too wonderful to be true, if it be consistent with the laws of nature.", "Michael Faraday", "Diary"},
            {"The Analytical Engine weaves algebraical patterns just as the Jacquard loom weaves flowers and leaves.", "Ada Lovelace", "Notes on the Analytical Engine"},
            {"From so simple a beginning endless forms most beautiful and most wonderful have been, and are being, evolved.", "Charles Darwin", "On the Origin of Species"},
            {"Ignorance more frequently begets confidence than does knowledge.", "Charles Darwin", "The Descent of Man"},
            {"In the fields of observation, chance favours only the prepared mind.", "Louis Pasteur", ""},
            {"One never notices what has been done; one can only see what remains to be done.", "Marie Curie", "Letter to her brother"},
            {"I am among those who think that science has great beauty.", "Marie Curie", ""},
            {"The most beautiful thing we can experience is the mysterious. It is the source of all true art and science.", "Albert Einstein", "The World As I See It"},
            {"Imagination is more important than knowledge.", "Albert Einstein", ""},
            {"Life is like riding a bicycle. To keep your balance you must keep moving.", "Albert Einstein", "Letter to his son Eduard"},
    };

    /** A quote's lasting name: its words without case, spaces or punctuation, so a typo fixed later still counts as shown. */
    static String key(String words) {
        return Integer.toHexString(words.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").hashCode());
    }

    /**
     * The next quote, by its place in {@link #ALL}: one not shown in this round, at random. When every
     * one has been shown a new round begins, and none of the last {@link #RECENT} shown comes back
     * until more than that many others have passed. Both {@code shown} (this round's keys) and {@code recent} (the latest keys,
     * oldest first) are updated.
     */
    static int next(Set<String> shown, List<String> recent, Random rnd) {
        List<Integer> open = open(shown, recent);
        if (open.isEmpty()) open = open(shown, java.util.Collections.<String>emptyList());
        if (open.isEmpty()) {
            // every one has been seen: a new round, which doesn't open with one just seen
            shown.clear();
            open = open(shown, recent);
            if (open.isEmpty()) open = open(shown, java.util.Collections.<String>emptyList());
        }
        int chosen = open.get(rnd.nextInt(open.size()));
        String k = key(ALL[chosen][0]);
        shown.add(k);
        recent.remove(k);
        recent.add(k);
        while (recent.size() > RECENT) recent.remove(0);
        return chosen;
    }

    private static List<Integer> open(Set<String> shown, List<String> recent) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < ALL.length; i++) {
            String k = key(ALL[i][0]);
            if (!shown.contains(k) && !recent.contains(k)) out.add(i);
        }
        return out;
    }
}
